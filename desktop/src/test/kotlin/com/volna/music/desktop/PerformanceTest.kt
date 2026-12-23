package com.volna.music.desktop

import com.volna.music.desktop.ui.BoundedRefresh
import com.volna.music.desktop.ui.FramePacer
import com.volna.music.desktop.ui.LowPower
import com.volna.music.desktop.ui.LowPowerMode
import com.volna.music.ui.components.decorativeDelayMs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PerformanceTest {
    private val frame = 16_000_000L

    /** Часы и ожидания подменены: [refresh] — на сколько продвигает время ожидание обновления экрана (0 — ждать нечем). */
    private class Clock(var t: Long = 1_000_000_000L, var refresh: Long = 0L) {
        var waits = 0
        var slept = 0L
        fun pacer(interval: Long) = FramePacer(
            intervalNanos = { interval }, waitRefresh = { waits++; t += refresh; refresh > 0 }, now = { t }, sleep = { slept += it; t += it },
        )
    }

    @Test fun rareFramesAreNotDelayed() {
        val c = Clock()
        val p = c.pacer(frame)
        repeat(5) { c.t += 250_000_000L; assertEquals(0L, p.beforeFrame()) }
        assertEquals(0, c.waits)
    }

    @Test fun backToBackFramesAreHeldWithoutScreenRefreshSignal() {
        val c = Clock()
        val p = c.pacer(frame)
        p.beforeFrame()
        c.t += 2_000_000L // кадр нарисован за 2 мс
        assertEquals(frame - 2_000_000L, p.beforeFrame())
    }

    @Test fun screenRefreshWaitIsEnoughOnItsOwn() {
        val c = Clock(refresh = 15_000_000L)
        val p = c.pacer(frame)
        p.beforeFrame()
        c.t += 1_000_000L
        p.beforeFrame()
        assertEquals(1, c.waits)
        assertEquals(0L, c.slept)
    }

    @Test fun earlyRefreshSignalStillKeepsTheCap() {
        val c = Clock(refresh = 1_000_000L)
        val p = c.pacer(frame)
        p.beforeFrame()
        p.beforeFrame()
        assertEquals(frame - 1_000_000L, c.slept)
    }

    @Test fun warmupFramesAreNotHeld() {
        var t = 1_000_000_000L
        var slept = 0L
        val p = FramePacer({ frame }, { false }, now = { t }, sleep = { slept += it; t += it }, freeFrames = 3)
        repeat(3) { assertFalse(p.warm); p.beforeFrame(); t += 1_000_000L }
        assertTrue(p.warm)
        assertEquals(0L, slept)
        p.beforeFrame()
        assertEquals(frame - 1_000_000L, slept)
    }

    @Test fun finishedWarmupStartsHoldingFrames() {
        var t = 1_000_000_000L
        var slept = 0L
        val p = FramePacer({ frame }, { false }, now = { t }, sleep = { slept += it; t += it }, freeFrames = 600)
        p.beforeFrame()
        t += 1_000_000L
        p.finishWarmup() // время прогрева вышло, а кадров набралось мало
        assertTrue(p.warm)
        p.beforeFrame()
        assertEquals(frame - 1_000_000L, slept)
    }

    @Test fun hungScreenRefreshDoesNotHoldTheCaller() {
        val release = java.util.concurrent.CountDownLatch(1)
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val refresh = BoundedRefresh({ calls.incrementAndGet(); release.await(); true }, capMs = 20)
        val started = System.nanoTime()
        assertFalse(refresh()) // не дождались за отведённое время
        repeat(50) { assertFalse(refresh()) } // пока прошлое ожидание висит, новые не копятся
        assertTrue(System.nanoTime() - started < 2_000_000_000L)
        assertEquals(1, calls.get())
        release.countDown()
        var ok = false
        for (i in 0 until 200) { if (refresh()) { ok = true; break }; Thread.sleep(5) }
        assertTrue(ok) // ожидание вернулось: снова пользуемся им
    }

    @Test fun decorativeClocksShareOneBeat() {
        val period = 1_000_000_000L / 30
        val mark = 1000 * period
        // часы, спросившие в разные моменты одного такта, просыпаются на одной отметке
        for (offset in longArrayOf(0L, 3_000_000L, 16_000_000L, 30_000_000L)) { // в т. ч. кадр вышел поздно: такт не пропускается
            val wake = mark + offset + decorativeDelayMs(mark + offset, 30) * 1_000_000
            assertTrue("$offset", wake - (mark + period) in 0L until 1_000_000L)
        }
        // таймер разбудил чуть раньше отметки: следующая пауза ведёт к следующей отметке, а не к этой же
        assertTrue(decorativeDelayMs(mark - 1_000_000L, 30) in 34L..35L)
        assertTrue(decorativeDelayMs(mark, 1000) >= 1L)
    }

    @Test fun intervalFollowsTheScreenButNeverExceedsTheCap() {
        assertEquals(1_000_000_000L / 144, FramePacer.interval(144, 500))
        assertEquals(1_000_000_000L / 60, FramePacer.interval(144, 60))
        assertEquals(1_000_000_000L / 60, FramePacer.interval(0, 500)) // частота неизвестна
    }

    @Test fun weakComputerIsTwoCoresOrFourGigabytes() {
        assertTrue(LowPower.isWeak(physicalCores = 2, logicalProcessors = 4, memoryMb = 8000))
        assertTrue(LowPower.isWeak(physicalCores = null, logicalProcessors = 2, memoryMb = null))
        assertTrue(LowPower.isWeak(physicalCores = 8, logicalProcessors = 16, memoryMb = 3900))
        assertFalse(LowPower.isWeak(physicalCores = 4, logicalProcessors = 8, memoryMb = 8000))
        assertFalse(LowPower.isWeak(physicalCores = null, logicalProcessors = 4, memoryMb = null))
    }

    @Test fun lowPowerHalvesDecorativeFrameRate() {
        assertEquals(30, LowPower.motionFps(focused = true, low = false))
        assertEquals(8, LowPower.motionFps(focused = false, low = false))
        assertEquals(15, LowPower.motionFps(focused = true, low = true))
        assertEquals(5, LowPower.motionFps(focused = false, low = true))
    }

    @Test fun unknownSavedModeMeansAutomatic() {
        assertEquals(LowPowerMode.AUTO, LowPowerMode.of(null))
        assertEquals(LowPowerMode.AUTO, LowPowerMode.of("что-то"))
        assertEquals(LowPowerMode.ON, LowPowerMode.of("on"))
    }
}
