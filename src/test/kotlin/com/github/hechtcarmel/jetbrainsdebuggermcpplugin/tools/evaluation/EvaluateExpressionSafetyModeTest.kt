package com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.evaluation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EvaluateExpressionSafetyModeTest {

    @Test
    fun `fromId resolves all stable ids`() {
        assertEquals(EvaluateExpressionSafetyMode.UNRESTRICTED, EvaluateExpressionSafetyMode.fromId("unrestricted"))
        assertEquals(EvaluateExpressionSafetyMode.DEFAULT_BLOCKLIST, EvaluateExpressionSafetyMode.fromId("default_blocklist"))
        assertEquals(EvaluateExpressionSafetyMode.READ_ONLY, EvaluateExpressionSafetyMode.fromId("read_only"))
    }

    @Test
    fun `fromId falls back to unrestricted for null or unknown ids`() {
        assertEquals(EvaluateExpressionSafetyMode.UNRESTRICTED, EvaluateExpressionSafetyMode.fromId(null))
        assertEquals(EvaluateExpressionSafetyMode.UNRESTRICTED, EvaluateExpressionSafetyMode.fromId(""))
        assertEquals(EvaluateExpressionSafetyMode.UNRESTRICTED, EvaluateExpressionSafetyMode.fromId("legacy-value"))
    }

    @Test
    fun `labels are suitable for settings UI`() {
        assertEquals("无限制", EvaluateExpressionSafetyMode.UNRESTRICTED.toString())
        assertEquals("默认黑名单", EvaluateExpressionSafetyMode.DEFAULT_BLOCKLIST.toString())
        assertEquals("只读模式", EvaluateExpressionSafetyMode.READ_ONLY.toString())
    }

    @Test
    fun `settings explanations make restrictions clear`() {
        assertTrue(EvaluateExpressionSafetyMode.UNRESTRICTED.explanation.contains("不做插件侧过滤"))
        assertTrue(EvaluateExpressionSafetyMode.DEFAULT_BLOCKLIST.explanation.contains("进程执行"))
        assertTrue(EvaluateExpressionSafetyMode.DEFAULT_BLOCKLIST.explanation.contains("自定义正则"))
        assertTrue(EvaluateExpressionSafetyMode.READ_ONLY.explanation.contains("赋值"))
        assertTrue(EvaluateExpressionSafetyMode.READ_ONLY.explanation.contains("方法调用"))
    }
}
