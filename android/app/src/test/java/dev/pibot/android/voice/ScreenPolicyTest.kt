package dev.pibot.android.voice

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenPolicyTest {
    @Test fun targetNeedsNormalizedFiniteCoordinatesAndText() {
        assertTrue(ScreenTarget(0f, 1f, "设置").valid())
        assertFalse(ScreenTarget(Float.NaN, 0f, "设置").valid())
        assertFalse(ScreenTarget(.5f, 1.01f, "设置").valid())
        assertFalse(ScreenTarget(.5f, .2f, " ").valid())
    }

    @Test fun clickRequiresExactVisibleNonSensitiveName() {
        assertTrue(ScreenPolicy.permitsClick("设置", "设置"))
        assertFalse(ScreenPolicy.permitsClick("设置", "删除设置"))
        for (name in listOf("转账", "确认付款", "发送", "同意", "Allow", "Delete", "OK", "Sign in", ""))
            assertFalse(ScreenPolicy.permitsClick(name, name))
    }

    @Test fun staleOrChangedScreensAreRejectedEvenWithIdenticalDimensions() {
        val samples = IntArray(100)
        assertTrue(ScreenPolicy.fresh(samples, samples, 900))
        assertFalse(ScreenPolicy.fresh(samples, samples, 20001))
        assertFalse(ScreenPolicy.fresh(samples, samples, -1))
        assertFalse(ScreenPolicy.fresh(samples, IntArray(101), 30))
        assertFalse(ScreenPolicy.fresh(samples, IntArray(100) { if (it < 3) 200 else 0 }, 200))
        assertTrue(ScreenPolicy.fresh(samples, IntArray(100) { if (it == 0) 200 else 0 }, 200))
    }
}
