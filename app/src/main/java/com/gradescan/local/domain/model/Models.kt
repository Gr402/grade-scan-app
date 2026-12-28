package com.gradescan.local.domain.model

/** Identity assessment states required by the frozen product rules. */
enum class IdentityState { IDLE, UNMATCHED, TENTATIVE, READY, CONFLICT }

/** Evidence origin for an activated workspace. */
enum class DecisionSource { AUTO, MANUAL }

/** A roster row as seen by the identity engine. */
data class RosterStudent(
    val studentId: String,
    val classId: String,
    val className: String,
    val name: String,
    val normalizedName: String,
    val studentNumber: String?,
    val normalizedStudentNumber: String?,
    val sourceRow: Int,
)

/** Raw OCR/parser output for one identity observation. Null means the field was not usable. */
data class ParsedFields(
    val name: String? = null,
    val className: String? = null,
    val studentNumber: String? = null,
) {
    val isEmpty: Boolean get() = name == null && className == null && studentNumber == null
}

/** A parsed workbook sheet: rows are 0-based, each row may be shorter than the widest row. */
data class SheetData(
    val name: String,
    val rows: List<List<String>>,
)

data class ParsedWorkbook(
    val format: String,
    val sheets: List<SheetData>,
)

data class HeaderMapping(
    val headerRowIndex: Int, // 0-based
    val nameCol: Int,
    val classCol: Int?,
    val studentNumberCol: Int?,
    val gradeCandidates: List<GradeColumnCandidate>,
    val defaultGradeCol: Int,
)

data class GradeColumnCandidate(val colIndex: Int, val header: String)

/** One student row extracted from a sheet after header mapping. */
data class ImportedRosterRow(
    val sourceRow: Int, // 1-based workbook row
    val name: String,
    val className: String?,
    val studentNumber: String?,
)

data class RosterImportPlan(
    val workbookFormat: String,
    val sheetName: String,
    val mapping: HeaderMapping,
    val rows: List<ImportedRosterRow>,
) {
    val usableRows: List<ImportedRosterRow> get() = rows.filter { it.name.isNotBlank() }
}

/** Suggested score from grade OCR. Never written to grade_current without a user tap. */
data class GradeSuggestion(
    val value: Int,
    val confidence: Float?,
    val rank: Int,
    val stableFrames: Int = 1,
    val bboxJson: String? = null,
    val modelVersionId: String? = null,
)

/** One throttled, locally processed identity OCR observation (not a grade record). */
data class ScanFrameResult(
    val rawText: String,
    val fields: ParsedFields,
    val atMonoMs: Long,
    val atUtcMs: Long,
    val frameSeq: Long,
    val latencyMs: Long,
    val imageWidth: Int,
    val imageHeight: Int,
    val engineName: String = "ML Kit Text Recognition v2 (Chinese, bundled)",
    val engineVersion: String = "16.0.1",
)

object GradeRules {
    const val MIN = 0
    const val MAX = 100

    /** Parse an input draft. Empty string is the legitimate "cleared" draft. */
    fun parseDraft(text: String): Result<Int?> {
        if (text.isEmpty()) return Result.success(null)
        if (!text.all { it in '0'..'9' }) return Result.failure(IllegalArgumentException("只能输入数字"))
        if (text.length > 3) return Result.failure(IllegalArgumentException("成绩最多三位"))
        val value = text.toIntOrNull() ?: return Result.failure(IllegalArgumentException("无法解析成绩"))
        if (value !in MIN..MAX) return Result.failure(IllegalArgumentException("成绩必须在 $MIN–$MAX 之间"))
        return Result.success(value)
    }

    /** Returns the next draft text after tapping a digit, or null if the key should be ignored. */
    fun appendDigit(currentText: String, digit: Char): String? {
        if (digit !in '0'..'9') return null
        if (currentText.length >= 3) return null
        // Avoid leading zero sequences like "08"; a single 0 standalone is valid.
        val candidate = if (currentText == "0") digit.toString() else currentText + digit
        return if (parseDraft(candidate).isSuccess) candidate else null
    }

    fun backspace(currentText: String): String = currentText.dropLast(1)

    fun isValidStored(value: Int?): Boolean = value == null || value in MIN..MAX
}
