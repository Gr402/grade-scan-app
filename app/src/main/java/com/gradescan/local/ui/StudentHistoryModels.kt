package com.gradescan.local.ui

import org.json.JSONObject

/** One append-only grade revision shown in the student history window. */
data class GradeHistoryEntry(
    val auditId: String,
    val value: Int?,
    val timestamp: Long,
    val sourceLabel: String,
    val eventLabel: String,
    val revision: Long?,
)

/**
 * Identity + grade history for one student, resolved through the PRIMARY workspace of the current
 * task. The current effective grade is always present even when it has no audit row (legacy data).
 */
data class StudentHistoryDetail(
    val studentId: String,
    val name: String,
    val className: String,
    val studentNumber: String?,
    val workspaceId: String?,
    val currentValue: Int?,
    val currentUpdatedAt: Long?,
    val currentRevision: Long,
    val currentAuditId: String?,
    val currentSourceLabel: String?,
    val history: List<GradeHistoryEntry>,
)

data class HistoricalGradeEditResult(
    val workspaceId: String,
    val value: Int?,
    val changed: Boolean,
)

internal fun auditGradeValue(afterJson: String?): Int? {
    if (afterJson.isNullOrBlank()) return null
    return runCatching {
        val obj = JSONObject(afterJson)
        if (obj.isNull("value")) null else obj.optInt("value")
    }.getOrNull()
}

internal fun gradeSourceLabel(source: String): String = when (source) {
    "MANUAL_KEYPAD" -> "数字键盘"
    "HISTORY_EDIT" -> "历史记录修改"
    "OCR_ACCEPT" -> "OCR 建议（人工点选）"
    "OCR_AUTO" -> "红笔推荐自动填入"
    "RECOVERY" -> "草稿恢复"
    "MANUAL_IDENTITY" -> "人工指定"
    "AUTO_IDENTITY" -> "自动识别"
    else -> source
}

internal fun gradeEventLabel(eventType: String): String = when (eventType) {
    "GRADE_CREATED" -> "首次录入"
    "GRADE_UPDATED" -> "修改成绩"
    "GRADE_CLEARED" -> "清除成绩"
    "GRADE_RESTORED" -> "历史修改"
    "GRADE_UNDONE", "UNDONE" -> "撤销"
    else -> eventType
}
