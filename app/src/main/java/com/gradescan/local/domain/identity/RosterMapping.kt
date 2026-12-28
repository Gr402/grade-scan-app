package com.gradescan.local.domain.identity

import com.gradescan.local.domain.model.GradeColumnCandidate
import com.gradescan.local.domain.model.HeaderMapping
import com.gradescan.local.domain.model.ParsedWorkbook
import com.gradescan.local.domain.model.RosterImportPlan
import com.gradescan.local.domain.model.SheetData
import com.gradescan.local.domain.model.ImportedRosterRow

/** Framework-free workbook header detection and roster-row extraction. Easy to unit test. */
object RosterMapping {
    private val nameHeaders = listOf("姓名", "学生姓名", "名字", "name")
    private val classHeaders = listOf("班级", "行政班", "教学班", "class")
    private val numberHeaders = listOf("学号", "学生学号", "考生号", "准考证号", "studentid", "studentnumber")
    private val gradeHints = listOf("期末", "平时", "期中", "总评", "综合", "成绩", "得分", "分数")
    private val nonGradeHeaders = listOf("序号", "备注", "班级", "学号", "姓名", "性别", "科目", "课程")

    private fun isNameHeader(h: String) = h in nameHeaders || h.contains("姓名")
    private fun isClassHeader(h: String) = h in classHeaders || h.contains("班级")
    private fun isNumberHeader(h: String) = h in numberHeaders || h.contains("学号") || h.contains("准考证号")

    /** Find the most likely header row (defaults to the first non-empty row if no labels match). */
    fun findHeaderRow(sheet: SheetData): Int {
        val names = sheet.rows.take(24).mapIndexed { i, row -> i to row.map { Normalizer.normalizeHeader(it) } }
        var best = -1
        var bestScore = 0
        for ((i, row) in names) {
            var score = 0
            if (row.any(::isNameHeader)) score += 5
            if (row.any(::isClassHeader)) score += 2
            if (row.any(::isNumberHeader)) score += 2
            if (score > bestScore) { best = i; bestScore = score }
        }
        if (best >= 0 && bestScore >= 4) return best
        return sheet.rows.indexOfFirst { row -> row.any { it.isNotBlank() } }.coerceAtLeast(0)
    }

    fun detectMapping(sheet: SheetData): HeaderMapping? {
        val headerIndex = findHeaderRow(sheet)
        val headerRow = sheet.rows.getOrNull(headerIndex) ?: return null
        val headers = headerRow.map { Normalizer.normalizeHeader(it) }
        val nameCol = headers.indexOfFirst(::isNameHeader).takeIf { it >= 0 } ?: return null
        val classCol = headers.indexOfFirst(::isClassHeader).takeIf { it >= 0 }
        val numberCol = headers.indexOfFirst(::isNumberHeader).takeIf { it >= 0 }
        val gradeCandidates = headers.mapIndexedNotNull { i, h ->
            if (i == nameCol || i == classCol || i == numberCol) return@mapIndexedNotNull null
            if (h.isEmpty() || nonGradeHeaders.any { h == Normalizer.normalizeHeader(it) || h.startsWith(Normalizer.normalizeHeader(it)) } && !h.contains("成绩")) return@mapIndexedNotNull null
            if (gradeHints.any { h.contains(it) }) GradeColumnCandidate(i, headerRow[i].trim()) else null
        }
        val defaultGrade = gradeCandidates.firstOrNull { it.header.contains("期末") }?.colIndex
            ?: gradeCandidates.firstOrNull { it.header.contains("成绩") }?.colIndex
            ?: gradeCandidates.firstOrNull()?.colIndex
            ?: return null
        return HeaderMapping(
            headerRowIndex = headerIndex,
            nameCol = nameCol,
            classCol = classCol,
            studentNumberCol = numberCol,
            gradeCandidates = gradeCandidates,
            defaultGradeCol = defaultGrade,
        )
    }

    /** Prefer the first non-empty sheet that has a detectable roster header; otherwise first non-empty. */
    fun chooseSheet(workbook: ParsedWorkbook): SheetData? {
        val nonEmpty = workbook.sheets.filter { s -> s.rows.any { r -> r.any { it.isNotBlank() } } }
        if (nonEmpty.isEmpty()) return null
        return nonEmpty.firstOrNull { detectMapping(it) != null } ?: nonEmpty.first()
    }

    fun extractRows(sheet: SheetData, mapping: HeaderMapping): List<ImportedRosterRow> {
        val out = ArrayList<ImportedRosterRow>()
        for (index in (mapping.headerRowIndex + 1) until sheet.rows.size) {
            val row = sheet.rows[index]
            fun cell(col: Int?): String = col?.let { row.getOrNull(it) }?.trim().orEmpty()
            val name = cell(mapping.nameCol)
            if (name.isEmpty()) continue
            val className = cell(mapping.classCol).takeIf { it.isNotEmpty() }
            val number = cell(mapping.studentNumberCol).takeIf { it.isNotEmpty() }
            out.add(ImportedRosterRow(sourceRow = index + 1, name = name, className = className, studentNumber = number))
        }
        return out
    }

    fun plan(workbook: ParsedWorkbook): RosterImportPlan? {
        val sheet = chooseSheet(workbook) ?: return null
        val mapping = detectMapping(sheet) ?: return null
        return RosterImportPlan(
            workbookFormat = workbook.format,
            sheetName = sheet.name,
            mapping = mapping,
            rows = extractRows(sheet, mapping),
        )
    }
}
