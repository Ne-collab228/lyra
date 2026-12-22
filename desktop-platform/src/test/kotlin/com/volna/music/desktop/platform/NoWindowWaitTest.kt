package com.volna.music.desktop.platform

import com.volna.music.desktop.platform.NoWindowWait.State
import org.junit.Assert.assertEquals
import org.junit.Test

/** Логика ожидания, когда окна пропали, а браузер жив (без браузера и без часов). */
class NoWindowWaitTest {
    private fun wait() = NoWindowWait(noticeNs = 10, giveUpNs = 31)

    @Test fun windowsGone_noticedThenExpired() {
        val w = wait()
        assertEquals(State.OPEN, w.update(100, sawWindow = true, windows = 0))
        assertEquals(State.OPEN, w.update(109, true, 0))
        assertEquals(State.GONE, w.update(110, true, 0))
        assertEquals(State.GONE, w.update(130, true, 0))
        assertEquals(State.EXPIRED, w.update(131, true, 0))
    }

    @Test fun windowBack_restartsCountdown() {
        val w = wait()
        w.update(100, true, 0)
        assertEquals(State.GONE, w.update(120, true, 0))
        assertEquals(State.OPEN, w.update(121, true, 1))
        assertEquals(State.OPEN, w.update(140, true, 0))
        assertEquals(State.GONE, w.update(170, true, 0))
        assertEquals(State.EXPIRED, w.update(171, true, 0))
    }

    @Test fun neverSeenUnknownOrDisabled_staysOpen() {
        val w = wait()
        assertEquals(State.OPEN, w.update(0, sawWindow = false, windows = 0))
        assertEquals(State.OPEN, w.update(1000, false, 0))
        assertEquals(State.OPEN, w.update(2000, true, -1))
        val off = NoWindowWait(noticeNs = 0, giveUpNs = 31)
        off.update(0, true, 0)
        assertEquals(State.OPEN, off.update(1000, true, 0))
    }
}
