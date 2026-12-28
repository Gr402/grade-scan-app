package com.gradescan.local.data

import androidx.room.withTransaction
import com.gradescan.local.data.db.AppDatabase
import com.gradescan.local.data.db.BatchEntity
import com.gradescan.local.data.db.CollectionTaskEntity
import com.gradescan.local.data.db.GradeCurrentEntity
import com.gradescan.local.data.db.RosterEntryEntity
import com.gradescan.local.data.db.RosterImportEntity
import com.gradescan.local.data.db.SchoolClassEntity
import com.gradescan.local.data.db.StudentEntity
import com.gradescan.local.data.db.StudentWorkspaceEntity
import com.gradescan.local.data.db.WorkItemEntity
import com.gradescan.local.data.db.WorkbookEntity
import com.gradescan.local.domain.identity.Normalizer
import com.gradescan.local.domain.identity.RosterMapping
import com.gradescan.local.domain.model.RosterImportPlan
import com.gradescan.local.excel.WorkbookReader
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class ClassSummary(val classId: String, val name: String, val studentCount: Int)

data class RosterImportResult(
    val taskId: String,
    val workbookId: String,
    val rosterImportId: String,
    val title: String,
    val fileName: String,
    val fileSha256: String,
    val format: String,
    val sheetName: String,
    val gradeColumnHeader: String,
    val gradeColumnIndex: Int,
    val studentCount: Int,
    val classCount: Int,
    val classes: List<ClassSummary>,
    val warnings: List<String>,
    val alreadyImported: Boolean,
)

/**
 * Direct on-device import of a roster workbook. Runs parsing off the main thread (caller's
 * IO coroutine) and writes the whole snapshot atomically in one Room transaction.
 *
 * It never writes to the source workbook and never sends data to a network.
 */
class RosterImporter(private val db: AppDatabase, private val filesDir: File? = null) {
    private val rosterDao = db.rosterDao()

    suspend fun importWorkbook(fileName: String, bytes: ByteArray, now: Long): RosterImportResult {
        val parsed = WorkbookReader.read(bytes, fileName)
        val plan = RosterMapping.plan(parsed) ?: error("未找到可用的名单表头（需要含“姓名”等列以及成绩列）")
        val sha = WorkbookReader.sha256(bytes)
        val sheet = parsed.sheets.first { it.name == plan.sheetName }
        val gradeHeader = sheet.rows[plan.mapping.headerRowIndex].getOrNull(plan.mapping.defaultGradeCol)?.trim().orEmpty()
        val rosterImportId = Normalizer.stableId("rosterimport", "$sha|${plan.sheetName}")
        val taskId = Normalizer.stableId(
            "task", "$rosterImportId|${plan.mapping.headerRowIndex}|${plan.mapping.defaultGradeCol}|$gradeHeader"
        )
        val workbookId = Normalizer.stableId("workbook", sha)
        // Keep an app-private copy of the exact indexed workbook bytes so exports can include a
        // source_workbook.<xls|xlsx> backup for generic Harnesses. Also backfills older tasks that
        // are re-imported after this feature was added.
        filesDir?.let { dir ->
            runCatching { SourceWorkbookStore.save(dir, workbookId, parsed.format, bytes) }
        }

        rosterDao.getTask(taskId)?.let { existing ->
            return buildExistingResult(existing, sha, fileName, parsed.format, gradeHeader, plan)
        }

        val warnings = ArrayList<String>()
        val usable = plan.usableRows
        if (usable.isEmpty()) error("工作表中没有可导入的学生行")
        val normalizedClassNameRows = usable.map { row ->
            val raw = row.className?.trim().orEmpty()
            val norm = Normalizer.normalizeClassName(raw)
            if (norm.isEmpty()) "未填写班级" to "未填写班级" else raw to norm
        }
        val classRawByNorm = LinkedHashMap<String, String>()
        normalizedClassNameRows.forEach { (raw, norm) -> classRawByNorm.putIfAbsent(norm, raw) }
        val classEntities = classRawByNorm.entries.mapIndexed { i, (norm, raw) ->
            SchoolClassEntity(
                classId = Normalizer.stableId("class", "$rosterImportId|$norm"),
                rosterImportId = rosterImportId, nameRaw = raw, nameNorm = norm, displayOrder = i,
            )
        }
        val classIdByNorm = classEntities.associate { it.nameNorm to it.classId }

        val numberCounts = usable.mapNotNull { it.studentNumber?.let(Normalizer::normalizeStudentNumber) }
            .groupingBy { it }.eachCount()
        val nameCounts = usable.map { Normalizer.normalizeName(it.name) }.filter { it.isNotEmpty() }.groupingBy { it }.eachCount()
        val missingNumbers = usable.count { it.studentNumber.isNullOrBlank() }
        val missingClasses = usable.count { it.className.isNullOrBlank() }
        val duplicateNumberGroups = numberCounts.values.count { it > 1 }
        val duplicateNameGroups = nameCounts.values.count { it > 1 }
        if (missingNumbers > 0) warnings.add("$missingNumbers 行缺少学号（保留为空，不生成虚假学号）")
        if (missingClasses > 0) warnings.add("$missingClasses 行缺少班级（归入“未填写班级”，仅作兜底）")
        if (duplicateNumberGroups > 0) warnings.add("$duplicateNumberGroups 组学号重复（身份将按歧义处理）")
        if (duplicateNameGroups > 0) warnings.add("$duplicateNameGroups 组同名（需更强交叉证据或人工选择）")

        val seenNumbers = HashMap<String, Int>()
        val students = LinkedHashMap<String, StudentEntity>()
        val entries = ArrayList<RosterEntryEntity>()
        val createdAt = now
        for ((index, row) in usable.withIndex()) {
            val nameNorm = Normalizer.normalizeName(row.name)
            if (nameNorm.isEmpty()) {
                warnings.add("第 ${row.sourceRow} 行姓名无法规范化，已跳过")
                continue
            }
            val (classRaw, classNorm) = normalizedClassNameRows[index]
            val classId = classIdByNorm.getValue(classNorm)
            val numberNorm = row.studentNumber?.let(Normalizer::normalizeStudentNumber)
            val occ = if (numberNorm != null) {
                val next = (seenNumbers[numberNorm] ?: 0) + 1
                seenNumbers[numberNorm] = next
                next
            } else 0
            val stableKey = if (numberNorm != null) {
                "no:$numberNorm|name:$nameNorm|occ:$occ"
            } else {
                "row:${row.sourceRow}|name:$nameNorm|class:$classNorm"
            }
            val studentId = Normalizer.stableId("student", stableKey)
            val rawNumber = row.studentNumber?.trim()?.takeIf { it.isNotEmpty() }
            students.putIfAbsent(
                studentId,
                StudentEntity(
                    studentId = studentId, displayName = row.name.trim(), normalizedName = nameNorm,
                    studentNumberRaw = rawNumber, studentNumberNorm = numberNorm, createdAt = createdAt,
                )
            )
            val cellRefs = buildCellRefs(plan, row.sourceRow)
            entries.add(
                RosterEntryEntity(
                    rosterEntryId = Normalizer.stableId("rosterentry", "$rosterImportId|${row.sourceRow}|$studentId"),
                    rosterImportId = rosterImportId, studentId = studentId, classId = classId,
                    sourceRow = row.sourceRow, sourceCellsJson = cellRefs,
                    nameAtImportRaw = row.name.trim(), studentNumberAtImportRaw = rawNumber,
                )
            )
        }
        if (entries.isEmpty()) error("没有有效学生行可导入")

        val title = fileName.substringBeforeLast('.').ifBlank { "名单任务" } + " · " + gradeHeader.ifBlank { "成绩" }
        val mappingJson = buildMappingJson(plan, sheet.rows[plan.mapping.headerRowIndex], gradeHeader)
        val stats = JSONObject().apply {
            put("studentCount", entries.size)
            put("classCount", classEntities.size)
            put("missingStudentNumberRows", missingNumbers)
            put("missingClassRows", missingClasses)
            put("duplicateStudentNumberGroups", duplicateNumberGroups)
            put("duplicateNameGroups", duplicateNameGroups)
        }.toString()
        val batches = classEntities.map { c ->
            BatchEntity(
                batchId = Normalizer.stableId("batch", "$taskId|${c.classId}"), taskId = taskId,
                classId = c.classId, createdAt = createdAt,
            )
        }
        val batchByClass = batches.associateBy { it.classId }
        val workItems = ArrayList<WorkItemEntity>(entries.size)
        val workspaces = ArrayList<StudentWorkspaceEntity>(entries.size)
        val grades = ArrayList<GradeCurrentEntity>(entries.size)
        for (e in entries) {
            val batchId = batchByClass.getValue(e.classId).batchId
            val workItemId = GradeRepository.primaryWorkItemId(batchId, e.studentId)
            val wsId = Normalizer.stableId("workspace", workItemId)
            workItems.add(
                WorkItemEntity(
                    workItemId = workItemId, batchId = batchId, studentId = e.studentId,
                    rosterEntryId = e.rosterEntryId, createdAt = createdAt,
                )
            )
            workspaces.add(
                StudentWorkspaceEntity(
                    workspaceId = wsId, workItemId = workItemId, batchId = batchId,
                    studentId = e.studentId, createdAt = createdAt,
                )
            )
            grades.add(GradeCurrentEntity(workspaceId = wsId, value = null, revision = 0, updatedAt = createdAt))
        }

        db.withTransaction {
            rosterDao.insertWorkbook(
                WorkbookEntity(
                    workbookId = workbookId, originalFilename = fileName, originalSha256 = sha,
                    format = parsed.format, metadataJson = JSONObject().put("sheetCount", parsed.sheets.size).toString(),
                    createdAt = createdAt,
                )
            )
            rosterDao.insertRosterImport(
                RosterImportEntity(
                    rosterImportId = rosterImportId, workbookId = workbookId, sourceSha256 = sha,
                    importedAt = createdAt, statsJson = stats,
                )
            )
            rosterDao.insertClasses(classEntities)
            rosterDao.insertStudents(students.values.toList())
            rosterDao.insertRosterEntries(entries)
            rosterDao.insertTask(
                CollectionTaskEntity(
                    taskId = taskId, workbookId = workbookId, rosterImportId = rosterImportId,
                    title = title, sheetName = plan.sheetName, headerRow = plan.mapping.headerRowIndex + 1,
                    columnMappingJson = mappingJson, createdAt = createdAt,
                )
            )
            rosterDao.insertBatches(batches)
            rosterDao.insertWorkItems(workItems)
            rosterDao.insertWorkspaces(workspaces)
            rosterDao.insertGrades(grades)
        }
        val countsByClass = entries.groupingBy { it.classId }.eachCount()
        return RosterImportResult(
            taskId = taskId, workbookId = workbookId, rosterImportId = rosterImportId, title = title,
            fileName = fileName, fileSha256 = sha, format = parsed.format, sheetName = plan.sheetName,
            gradeColumnHeader = gradeHeader, gradeColumnIndex = plan.mapping.defaultGradeCol,
            studentCount = entries.size, classCount = classEntities.size,
            classes = classEntities.map { ClassSummary(it.classId, it.nameRaw, countsByClass[it.classId] ?: 0) },
            warnings = warnings, alreadyImported = false,
        )
    }

    private suspend fun buildExistingResult(
        existing: CollectionTaskEntity, sha: String, fileName: String, format: String,
        gradeHeader: String, plan: RosterImportPlan,
    ): RosterImportResult {
        val entries = rosterDao.entriesForImport(existing.rosterImportId)
        val classes = rosterDao.classesForImport(existing.rosterImportId)
        val counts = entries.groupingBy { it.classId }.eachCount()
        val gradeIdx = runCatching {
            JSONObject(existing.columnMappingJson).getJSONObject("grade").getInt("col")
        }.getOrDefault(plan.mapping.defaultGradeCol)
        return RosterImportResult(
            taskId = existing.taskId, workbookId = existing.workbookId, rosterImportId = existing.rosterImportId,
            title = existing.title, fileName = fileName, fileSha256 = sha, format = format,
            sheetName = existing.sheetName, gradeColumnHeader = gradeHeader, gradeColumnIndex = gradeIdx,
            studentCount = entries.size, classCount = classes.size,
            classes = classes.map { ClassSummary(it.classId, it.nameRaw, counts[it.classId] ?: 0) },
            warnings = emptyList(), alreadyImported = true,
        )
    }

    private fun buildMappingJson(plan: RosterImportPlan, headerRow: List<String>, gradeHeader: String): String {
        val m = plan.mapping
        val mapping = JSONObject()
        mapping.put("sheetName", plan.sheetName)
        mapping.put("headerRow", m.headerRowIndex + 1)
        mapping.put("name", colMapping(headerRow, m.nameCol))
        m.classCol?.let { mapping.put("class", colMapping(headerRow, it)) }
        m.studentNumberCol?.let { mapping.put("studentNumber", colMapping(headerRow, it)) }
        mapping.put("grade", colMapping(headerRow, m.defaultGradeCol))
        val candidates = JSONArray()
        for (c in m.gradeCandidates) {
            candidates.put(JSONObject().put("col", c.colIndex).put("letter", columnLetter(c.colIndex)).put("header", c.header))
        }
        mapping.put("gradeCandidates", candidates)
        mapping.put("gradeHeader", gradeHeader)
        return mapping.toString()
    }

    private fun colMapping(headerRow: List<String>, col: Int): JSONObject =
        JSONObject().put("col", col).put("letter", columnLetter(col)).put("header", headerRow.getOrNull(col)?.trim().orEmpty())

    private fun buildCellRefs(plan: RosterImportPlan, sourceRow: Int): String {
        val m = plan.mapping
        return JSONObject().apply {
            put("name", columnLetter(m.nameCol) + sourceRow)
            m.classCol?.let { put("class", columnLetter(it) + sourceRow) }
            m.studentNumberCol?.let { put("studentNumber", columnLetter(it) + sourceRow) }
            put("grade", columnLetter(m.defaultGradeCol) + sourceRow)
        }.toString()
    }

    private fun columnLetter(col: Int): String {
        var n = col + 1
        val sb = StringBuilder()
        while (n > 0) {
            val rem = (n - 1) % 26
            sb.insert(0, ('A' + rem))
            n = (n - 1) / 26
        }
        return sb.toString()
    }
}
