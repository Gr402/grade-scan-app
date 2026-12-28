package com.gradescan.local

import com.gradescan.local.ui.TorchFeedback
import org.junit.Assert.assertEquals
import org.junit.Test

class TorchFeedbackTest {
    @Test
    fun turningOffSuccessReportsClosedNotFailed() {
        assertEquals("闪光灯常亮已关闭", TorchFeedback.resultMessage(turningOn = false, success = true, error = null))
    }

    @Test
    fun turningOnSuccessReportsOpened() {
        assertEquals("闪光灯常亮已开启", TorchFeedback.resultMessage(turningOn = true, success = true, error = null))
    }

    @Test
    fun failurePrefersUnderlyingErrorThenFallback() {
        assertEquals("当前设备没有可用闪光灯", TorchFeedback.resultMessage(false, false, "当前设备没有可用闪光灯"))
        assertEquals("闪光灯切换失败", TorchFeedback.resultMessage(true, false, null))
        assertEquals("闪光灯切换失败", TorchFeedback.resultMessage(false, false, "  "))
    }
}
