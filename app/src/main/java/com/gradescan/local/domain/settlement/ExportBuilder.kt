package com.gradescan.local.domain.settlement

import androidx.room.withTransaction
import com.gradescan.local.data.SourceWorkbookStore
import com.gradescan.local.data.db.AppDatabase
import com.gradescan.local.data.db.ExceptionCaseEntity
import com.gradescan.local.data.db.SettlementReportEntity
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class ExportFileHash(val path: String, val bytes: Int, val sha256: String)

data class ExportPackage(
    val exportId: String,
    val fileName: String,
    val status: String, // CLEAN_EXPORT / EXPORT_WITH_EXCEPTIONS / BLOCKED
    val zipBytes: ByteArray?,
    val summary: String,
    val totalStudents: Int,
    val recordedCount: Int,
    val unscannedCount: Int,
    val scannedWithoutGradeCount: Int,
    val openWarnings: Int,
    val openBlockers: Int,
    val blockerMessages: List<String>,
    val hashes: List<ExportFileHash>,
)

/**
 * Builds a single task-level ZIP for Harness consumption, containing all per-class batches of one
 * collection task. Settlement is read-only with respect to grades; it only reconciles derived
 * exception_case rows and records a settlement_report. No OCR training samples/crops are exported.
 */
class ExportBuilder(private val db: AppDatabase, private val filesDir: File? = null) {
    private val scanDao = db.scanDao()
    private val rosterDao = db.rosterDao()
    private val gradeDao = db.gradeDao()

    private data class Derived(
        val key: String, val type: String, val severity: String,
        val batchId: String?, val workspaceId: String?, val studentId: String?, val detail: String,
    )

    suspend fun build(taskId: String, now: Long, appVersion: String): ExportPackage {
        val exportId = UUID.randomUUID().toString()
        return db.withTransaction {
            val task = rosterDao.getTask(taskId) ?: error("当前没有活动采集任务")
            val workbook = rosterDao.getWorkbook(task.workbookId) ?: error("缺少工作簿元数据")
            val classes = rosterDao.classesForImport(task.rosterImportId)
            val entries = rosterDao.entriesForImport(task.rosterImportId)
            val students = rosterDao.allStudents().associateBy { it.studentId }
            val batches = rosterDao.batchesForTask(taskId)
            val items = scanDao.workItemsForTask(taskId)
            val workspaces = scanDao.workspacesForTask(taskId)
            val grades = scanDao.gradesForTask(taskId)
            val audits = scanDao.auditsForTask(taskId)
            val wsById = workspaces.associateBy { it.workspaceId }
            val wsByWorkItem = workspaces.associateBy { it.workItemId }
            val gradeByWs = grades.associateBy { it.workspaceId }
            val classById = classes.associateBy { it.classId }
            val batchById = batches.associateBy { it.batchId }
            val batchByClass = batches.associateBy { it.classId }
            val primaryItems = items.filter { it.ordinal == 1 }
            val gradeAuditsByWs = audits.filter { it.revision != null && it.workspaceId != null }.groupBy { it.workspaceId!! }

            // ---------- derive reconciliation checks ----------
            val derived = LinkedHashMap<String, Derived>()
            for (item in primaryItems) {
                val ws = wsByWorkItem[item.workItemId]
                val g = ws?.let { gradeByWs[it.workspaceId] }
                if (ws == null || g == null) {
                    val key = "AUDIT_MISMATCH:item:${item.workItemId}"
                    derived[key] = Derived(
                        key, "AUDIT_MISMATCH", "BLOCKER", item.batchId, ws?.workspaceId, item.studentId,
                        "工作项缺少对应工作区或成绩投影"
                    )
                    continue
                }
                if (ws.activationCount == 0 && g.value == null) {
                    val key = "NOT_SCANNED:${ws.workspaceId}"
                    derived[key] = Derived(key, "NOT_SCANNED", "WARN", ws.batchId, ws.workspaceId, ws.studentId,
                        "名册内学生尚未进入过可录入工作区")
                }
                if (ws.activationCount > 0 && g.value == null) {
                    val key = "GRADE_EMPTY:${ws.workspaceId}"
                    derived[key] = Derived(key, "GRADE_EMPTY", "WARN", ws.batchId, ws.workspaceId, ws.studentId,
                        "已激活工作区但当前没有有效成绩")
                }
                if (g.value != null && g.value !in 0..100) {
                    val key = "GRADE_OUT_OF_RANGE:${ws.workspaceId}:${g.revision}"
                    derived[key] = Derived(key, "GRADE_OUT_OF_RANGE", "BLOCKER", ws.batchId, ws.workspaceId, ws.studentId,
                        "有效成绩 ${g.value} 超出 0–100 整数范围")
                }
                val gradeAudits = gradeAuditsByWs[ws.workspaceId].orEmpty()
                val latest = gradeAudits.maxByOrNull { it.batchSeq }
                val consistent = if (g.revision == 0L) {
                    g.value == null && latest == null && g.lastAuditId == null
                } else {
                    latest != null && latest.revision == g.revision && latest.auditId == g.lastAuditId &&
                        valueFromAuditJson(latest.afterJson) == g.value
                }
                if (!consistent) {
                    val key = "AUDIT_MISMATCH:${ws.workspaceId}"
                    derived[key] = Derived(key, "AUDIT_MISMATCH", "BLOCKER", ws.batchId, ws.workspaceId, ws.studentId,
                        "当前有效成绩与最新成绩审计不一致（审计不可信，禁止导出）")
                }
                if (ws.activationCount > 1 && g.value != null) {
                    val key = "DUPLICATE_WORK_SUSPECTED:${ws.workspaceId}"
                    derived[key] = Derived(key, "DUPLICATE_WORK_SUSPECTED", "WARN", ws.batchId, ws.workspaceId, ws.studentId,
                        "该学生已有多轮激活记录且存在有效成绩；默认只保留一份主成绩，需人工复核是否重复作业")
                }
            }

            val derivedTypes = setOf("NOT_SCANNED", "GRADE_EMPTY", "GRADE_OUT_OF_RANGE", "AUDIT_MISMATCH", "DUPLICATE_WORK_SUSPECTED")
            val existing = scanDao.exceptionsForTask(taskId).associateBy { it.dedupeKey }
            for ((key, d) in derived) {
                val ex = existing[key]
                if (ex == null) {
                    scanDao.upsertException(
                        ExceptionCaseEntity(
                            exceptionId = UUID.randomUUID().toString(), taskId = taskId, batchId = d.batchId,
                            workspaceId = d.workspaceId, studentId = d.studentId, type = d.type,
                            severity = d.severity, status = "OPEN", dedupeKey = key,
                            detailJson = JSONObject().put("detail", d.detail).toString(), createdAt = now, updatedAt = now,
                        )
                    )
                } else if (ex.status != "OPEN" || ex.severity != d.severity || ex.detailJson != JSONObject().put("detail", d.detail).toString()) {
                    scanDao.upsertException(
                        ex.copy(
                            type = d.type, severity = d.severity, status = "OPEN", detailJson = JSONObject().put("detail", d.detail).toString(),
                            updatedAt = now, resolvedAt = null, resolvedByAuditId = null, resolutionNote = null,
                        )
                    )
                }
            }
            for (ex in existing.values) {
                if (ex.type in derivedTypes && ex.status == "OPEN" && ex.dedupeKey !in derived) {
                    scanDao.upsertException(
                        ex.copy(status = "RESOLVED", updatedAt = now, resolvedAt = now, resolutionNote = "系统复核：条件已消除")
                    )
                }
            }
            val allExceptions = scanDao.exceptionsForTask(taskId).sortedWith(compareBy({ it.severity }, { it.type }, { it.dedupeKey }))
            val openExceptions = allExceptions.filter { it.status == "OPEN" }
            val blockers = openExceptions.filter { it.severity == "BLOCKER" }
            val warnings = openExceptions.filter { it.severity != "BLOCKER" }
            val status = when {
                blockers.isNotEmpty() -> "BLOCKED"
                warnings.isNotEmpty() -> "EXPORT_WITH_EXCEPTIONS"
                else -> "CLEAN_EXPORT"
            }
            val recorded = primaryItems.count { gradeByWs[wsByWorkItem[it.workItemId]?.workspaceId]?.value != null }
            val unscanned = derived.values.count { it.type == "NOT_SCANNED" }
            val scannedWithoutGrade = derived.values.count { it.type == "GRADE_EMPTY" }
            val counts = JSONObject().apply {
                put("totalStudents", entries.size)
                put("recordedGrades", recorded)
                put("unscannedStudents", unscanned)
                put("scannedWithoutGrade", scannedWithoutGrade)
                put("openWarnings", warnings.size)
                put("openBlockers", blockers.size)
                put("classes", classes.size)
                put("batches", batches.size)
                put("auditEvents", audits.size)
            }
            val blockerMessages = blockers.map { ex ->
                val s = ex.studentId?.let { students[it]?.displayName }
                "${ex.type}: ${s ?: ex.workspaceId ?: ex.dedupeKey}"
            }
            val summary = buildString {
                append("学生 ${entries.size} 人 · 有效成绩 $recorded 人 · 未扫描 $unscanned 人 · 已扫描但无成绩 $scannedWithoutGrade 人\n")
                append("未解决异常：警告 ${warnings.size} 项 · 阻断 ${blockers.size} 项\n")
                append("结算结果：").append(
                    when (status) {
                        "CLEAN_EXPORT" -> "正常导出"
                        "EXPORT_WITH_EXCEPTIONS" -> "带异常清单导出"
                        else -> "禁止结算（未生成成绩 ZIP）"
                    }
                )
            }

            if (status == "BLOCKED") {
                val reportId = exportId
                scanDao.insertSettlement(
                    SettlementReportEntity(
                        exportId = reportId, batchId = batches.firstOrNull()?.batchId ?: taskId, createdAt = now,
                        status = status, rulesVersion = RULES_VERSION, dataVersion = audits.size.toLong(),
                        countsJson = counts.toString(), filesManifestJson = null, zipSha256 = null,
                        localZipRef = null, appVersion = appVersion,
                    )
                )
                return@withTransaction ExportPackage(
                    exportId = exportId, fileName = "", status = status, zipBytes = null, summary = summary,
                    totalStudents = entries.size, recordedCount = recorded, unscannedCount = unscanned,
                    scannedWithoutGradeCount = scannedWithoutGrade, openWarnings = warnings.size,
                    openBlockers = blockers.size, blockerMessages = blockerMessages, hashes = emptyList(),
                )
            }

            // ---------- data files ----------
            val studentsObj = JSONObject().apply {
                put("schema_version", 1)
                put("task_id", taskId)
                put("export_id", exportId)
                val arr = JSONArray()
                for (e in entries.sortedWith(compareBy({ classById[it.classId]?.displayOrder ?: 0 }, { it.sourceRow }))) {
                    val s = students[e.studentId] ?: continue
                    val cls = classById[e.classId]
                    val batch = batchByClass[e.classId]
                    val ws = batch?.let { b -> wsByWorkItem[com.gradescan.local.data.GradeRepository.primaryWorkItemId(b.batchId, e.studentId)] }
                    val o = JSONObject()
                    o.put("student_id", e.studentId) // internal stable UUID, NOT the real student number
                    o.put("name", s.displayName)
                    o.put("class_id", e.classId)
                    o.put("class_name", cls?.nameRaw ?: "")
                    o.put("student_number", s.studentNumberRaw ?: JSONObject.NULL)
                    o.put("batch_id", batch?.batchId ?: JSONObject.NULL)
                    o.put("workspace_id", ws?.workspaceId ?: JSONObject.NULL)
                    o.put("primary_work_item_id", ws?.workItemId ?: JSONObject.NULL)
                    o.put("source_row", e.sourceRow)
                    o.put("source_cells", runCatching { JSONObject(e.sourceCellsJson ?: "{}") }.getOrDefault(JSONObject()))
                    arr.put(o)
                }
                put("students", arr)
            }
            val gradesCsv = buildGradesCsv(entries, items, grades, workspaces, students, classById, batchById)
            val exceptionsObj = JSONObject().apply {
                put("schema_version", 1)
                put("task_id", taskId)
                put("export_id", exportId)
                put("status", status)
                put("counts", counts)
                val arr = JSONArray()
                for (ex in allExceptions) {
                    arr.put(JSONObject().apply {
                        put("exception_id", ex.exceptionId)
                        put("type", ex.type)
                        put("severity", ex.severity)
                        put("status", ex.status)
                        put("batch_id", ex.batchId ?: JSONObject.NULL)
                        put("workspace_id", ex.workspaceId ?: JSONObject.NULL)
                        put("student_id", ex.studentId ?: JSONObject.NULL)
                        put("student_name", ex.studentId?.let { students[it]?.displayName } ?: JSONObject.NULL)
                        put("dedupe_key", ex.dedupeKey)
                        put("detail", runCatching { JSONObject(ex.detailJson ?: "{}") }.getOrDefault(JSONObject()))
                        put("created_at", ex.createdAt)
                        put("updated_at", ex.updatedAt ?: JSONObject.NULL)
                        put("resolved_at", ex.resolvedAt ?: JSONObject.NULL)
                        put("resolution_note", ex.resolutionNote ?: JSONObject.NULL)
                    })
                }
                put("exceptions", arr)
            }
            val auditObj = JSONObject().apply {
                put("schema_version", 1)
                put("task_id", taskId)
                put("export_id", exportId)
                val arr = JSONArray()
                for (a in audits) {
                    arr.put(JSONObject().apply {
                        put("audit_id", a.auditId)
                        put("batch_id", a.batchId)
                        put("batch_seq", a.batchSeq)
                        put("workspace_id", a.workspaceId ?: JSONObject.NULL)
                        put("student_id", a.studentId ?: JSONObject.NULL)
                        put("event_type", a.eventType)
                        put("actor", a.actor)
                        put("source", a.source)
                        put("before", a.beforeJson?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject.NULL)
                        put("after", a.afterJson?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject.NULL)
                        put("revision", a.revision ?: JSONObject.NULL)
                        put("related_audit_id", a.relatedAuditId ?: JSONObject.NULL)
                        put("op_id", a.opId)
                        put("session_id", a.sessionId ?: JSONObject.NULL)
                        put("episode_id", a.episodeId ?: JSONObject.NULL)
                        put("occurred_at", a.occurredAt)
                        put("recorded_at", a.recordedAt)
                    })
                }
                put("events", arr)
            }

            // protocol v2: self-describing guide for ANY generic AI Harness + original source
            // workbook backup (when available in app-private storage) for exact cell comparison.
            val taskMapping = runCatching { JSONObject(task.columnMappingJson) }.getOrDefault(JSONObject())
            val gradeMapping = taskMapping.optJSONObject("grade")
            val gradeHeader = gradeMapping?.optString("header").orEmpty()
            val gradeLetter = gradeMapping?.optString("letter").orEmpty()
            val sourceBytes = SourceWorkbookStore.loadVerified(
                filesDir, workbook.workbookId, workbook.format, workbook.originalSha256,
            )
            val sourceEntryName = if (sourceBytes != null) SourceWorkbookStore.exportEntryName(workbook.format) else null
            val guideBytes = HarnessGuide.build(
                HarnessGuide.Info(
                    taskTitle = task.title,
                    taskId = taskId,
                    workbookOriginalFilename = workbook.originalFilename,
                    workbookFormat = workbook.format,
                    workbookOriginalSha256 = workbook.originalSha256,
                    sheetName = task.sheetName,
                    gradeHeader = gradeHeader,
                    gradeColumnLetter = gradeLetter,
                    studentCount = entries.size,
                    recordedCount = recorded,
                    sourceCopyEntryName = sourceEntryName,
                )
            ).toByteArray(Charsets.UTF_8)
            val dataFiles = linkedMapOf<String, ByteArray>()
            dataFiles[HarnessGuide.FILE_NAME] = guideBytes
            if (sourceBytes != null && sourceEntryName != null) dataFiles[sourceEntryName] = sourceBytes
            dataFiles["students.json"] = studentsObj.toString(2).toByteArray(Charsets.UTF_8)
            dataFiles["grades.csv"] = gradesCsv.toByteArray(Charsets.UTF_8)
            dataFiles["exceptions.json"] = exceptionsObj.toString(2).toByteArray(Charsets.UTF_8)
            dataFiles["audit_log.json"] = auditObj.toString(2).toByteArray(Charsets.UTF_8)
            val hashList = dataFiles.map { (path, bytes) -> ExportFileHash(path, bytes.size, sha256(bytes)) }
            val manifestObj = JSONObject().apply {
                put("package_format", "gradescan-task-package")
                put("schema_version", 2)
                put("protocol_version", 2)
                put("export_id", exportId)
                put("exported_at", Instant.ofEpochMilli(now).toString())
                put("app_version", appVersion)
                put("settlement_status", status)
                put("rules_version", RULES_VERSION)
                put("guide_file", HarnessGuide.FILE_NAME)
                put("task", JSONObject().apply {
                    put("task_id", taskId)
                    put("title", task.title)
                    put("sheet_name", task.sheetName)
                    put("header_row", task.headerRow)
                    put("grade_min", task.gradeMin)
                    put("grade_max", task.gradeMax)
                    put("grade_type", task.gradeType)
                    put("column_mapping", taskMapping)
                })
                put("workbook", JSONObject().apply {
                    put("workbook_id", workbook.workbookId)
                    put("original_filename", workbook.originalFilename ?: JSONObject.NULL)
                    put("original_sha256", workbook.originalSha256)
                    put("format", workbook.format)
                    put("read_only_source", true)
                    put("source_copy_included", sourceBytes != null)
                    put("source_copy_filename", sourceEntryName ?: JSONObject.NULL)
                })
                put("batches", JSONArray().apply {
                    for (b in batches) {
                        val cls = classById[b.classId]
                        val count = entries.count { it.classId == b.classId }
                        put(JSONObject().apply {
                            put("batch_id", b.batchId); put("class_id", b.classId)
                            put("class_name", cls?.nameRaw ?: ""); put("status", b.status); put("student_count", count)
                        })
                    }
                })
                put("data_version", JSONObject().put("audit_event_count", audits.size).put("persisted_settlement_report_id", exportId))
                put("counts", counts)
                put("files", JSONArray().apply {
                    for (h in hashList) put(JSONObject().put("path", h.path).put("bytes", h.bytes).put("sha256", h.sha256))
                })
                put("privacy", JSONObject().put("local_only", true)
                    .put("contains_training_samples", false).put("contains_cropped_images", false)
                    .put("contains_source_workbook", sourceBytes != null))
            }
            // Recompute data version with the final export_id (manifest written after it is known).
            val manifestBytes = manifestObj.toString(2).toByteArray(Charsets.UTF_8)
            val bos = ByteArrayOutputStream()
            ZipOutputStream(bos).use { zip ->
                fun putFile(name: String, bytes: ByteArray) {
                    val entry = ZipEntry(name)
                    entry.time = now
                    zip.putNextEntry(entry)
                    zip.write(bytes)
                    zip.closeEntry()
                }
                putFile("manifest.json", manifestBytes)
                for ((path, bytes) in dataFiles) putFile(path, bytes)
            }
            val zipBytes = bos.toByteArray()
            val zipSha = sha256(zipBytes)
            val report = SettlementReportEntity(
                exportId = exportId, batchId = batches.firstOrNull()?.batchId ?: taskId, createdAt = now,
                status = status, rulesVersion = RULES_VERSION, dataVersion = audits.size.toLong(),
                countsJson = counts.toString(),
                filesManifestJson = JSONArray().apply {
                    put(JSONObject().put("path","manifest.json").put("bytes",manifestBytes.size).put("sha256",sha256(manifestBytes)))
                    for (h in hashList) put(JSONObject().put("path",h.path).put("bytes",h.bytes).put("sha256",h.sha256))
                }.toString(),
                zipSha256 = zipSha, localZipRef = null, appVersion = appVersion,
            )
            scanDao.insertSettlement(report)
            val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date(now))
            ExportPackage(
                exportId = exportId, fileName = "gradescan-${taskId.take(8)}-$stamp.zip", status = status,
                zipBytes = zipBytes, summary = summary, totalStudents = entries.size, recordedCount = recorded,
                unscannedCount = unscanned, scannedWithoutGradeCount = scannedWithoutGrade,
                openWarnings = warnings.size, openBlockers = blockers.size, blockerMessages = blockerMessages,
                hashes = hashList + ExportFileHash("manifest.json", manifestBytes.size, sha256(manifestBytes)),
            )
        }
    }

    private fun buildGradesCsv(
        entries: List<com.gradescan.local.data.db.RosterEntryEntity>,
        items: List<com.gradescan.local.data.db.WorkItemEntity>,
        grades: List<com.gradescan.local.data.db.GradeCurrentEntity>,
        workspaces: List<com.gradescan.local.data.db.StudentWorkspaceEntity>,
        students: Map<String, com.gradescan.local.data.db.StudentEntity>,
        classById: Map<String, com.gradescan.local.data.db.SchoolClassEntity>,
        batchById: Map<String, com.gradescan.local.data.db.BatchEntity>,
    ): String {
        val wsByWorkItem = workspaces.associateBy { it.workItemId }
        val gradeByWs = grades.associateBy { it.workspaceId }
        val sb = StringBuilder()
        sb.append("batch_id,class_name,student_id,student_name,student_number,work_ordinal,grade,status,revision,updated_at,workspace_id\r\n")
        for (item in items) {
            val ws = wsByWorkItem[item.workItemId]
            val g = ws?.let { gradeByWs[it.workspaceId] }
            val s = students[item.studentId]
            val cls = batchById[item.batchId]?.let { classById[it.classId] }
            val statusText = when {
                g?.value != null -> "RECORDED"
                ws != null && ws.activationCount > 0 -> "SCANNED_NO_GRADE"
                else -> "NOT_SCANNED"
            }
            val fields = listOf(
                item.batchId, cls?.nameRaw ?: "", item.studentId, s?.displayName ?: "",
                s?.studentNumberRaw ?: "", item.ordinal.toString(), g?.value?.toString() ?: "",
                statusText, g?.revision?.toString() ?: "", g?.updatedAt?.toString() ?: "",
                ws?.workspaceId ?: "",
            )
            sb.append(fields.joinToString(",") { csv(it) }).append("\r\n")
        }
        return sb.toString()
    }

    private fun csv(value: String): String {
        return if (value.any { it == ',' || it == '"' || it == '\n' || it == '\r' } || value.startsWith(" ") || value.endsWith(" ")) {
            "\"" + value.replace("\"", "\"\"") + "\""
        } else value
    }

    private fun valueFromAuditJson(json: String?): Int? {
        if (json == null) return null
        return runCatching { JSONObject(json).opt("value").let { if (it == null || it == JSONObject.NULL) null else (it as Number).toInt() } }.getOrNull()
    }

    companion object {
        const val RULES_VERSION = "settlement-v1"
        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
