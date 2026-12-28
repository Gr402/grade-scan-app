package com.gradescan.local.domain.model

/** Provenance strings persisted with grade drafts and audits. */
object GradeInputSources {
    const val MANUAL_KEYPAD = "MANUAL_KEYPAD"
    const val OCR_ACCEPT = "OCR_ACCEPT"
    /** The 红笔推荐 switch auto-filled a single stable suggestion without a tap. */
    const val OCR_AUTO = "OCR_AUTO"
    const val RECOVERY = "RECOVERY"

    /** True for values derived from a red-pen suggestion (human tap or switch-enabled auto-fill). */
    fun isOcr(source: String?): Boolean = source == OCR_ACCEPT || source == OCR_AUTO
}
