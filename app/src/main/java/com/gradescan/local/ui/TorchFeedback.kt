package com.gradescan.local.ui

/**
 * Pure feedback text for the "闪光灯常亮" toggle.
 *
 * CameraScanner reports success/failure independently from the requested torch state; when the
 * teacher turns the torch OFF, success must still say "已关闭" (previously the target state
 * `false` was passed as the success flag and misreported as "闪光灯切换失败").
 */
object TorchFeedback {
    fun resultMessage(turningOn: Boolean, success: Boolean, error: String?): String = when {
        success -> if (turningOn) "闪光灯常亮已开启" else "闪光灯常亮已关闭"
        !error.isNullOrBlank() -> error
        else -> "闪光灯切换失败"
    }
}
