package com.volna.music.player

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DiagLogTest {
    private var now = 100_000L

    @Before fun setUp() { DiagLog.nowMs = { now } }
    @After fun tearDown() { DiagLog.nowMs = System::currentTimeMillis }

    @Test fun `markDropout writes marker with only the last 3 seconds of context`() {
        DiagLog.d("Beat", "старая строка")
        now += 5_000
        DiagLog.d("Beat", "свежая 1")
        now += 2_000
        DiagLog.d("Beat", "свежая 2")
        now += 500
        val lines = DiagLog.markDropout()
        assertEquals("=== ПОЛЬЗОВАТЕЛЬ: ПРЕРВАЛОСЬ ===", lines.first())
        assertTrue(lines.any { it.contains("свежая 1") })
        assertTrue(lines.any { it.contains("свежая 2") })
        assertTrue("старая не должна попасть: $lines", lines.none { it.contains("старая строка") })
    }
}
