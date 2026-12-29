package com.volna.music.player.clip

import com.volna.music.data.settings.toSettings
import com.volna.music.data.settings.write
import com.volna.music.domain.ClipMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipRulesTest {

    private val ok = ClipConditions(ClipMode.WIFI_ONLY, online = true, wifi = true, powerSave = false, foreground = true, surfaceVisible = true)

    @Test fun `clip is allowed only with screen, network and setting`() {
        assertTrue(ok.allowed)
        assertFalse(ok.copy(foreground = false).allowed)
        assertFalse("экран погашен", ok.copy(screenOn = false).allowed)
        assertFalse(ok.copy(surfaceVisible = false).allowed)
        assertFalse(ok.copy(powerSave = true).allowed)
        assertFalse(ok.copy(online = false).allowed)
        assertFalse("по умолчанию только Wi-Fi", ok.copy(wifi = false).allowed)
        assertTrue(ok.copy(mode = ClipMode.ALWAYS, wifi = false).allowed)
        assertFalse(ok.copy(mode = ClipMode.ALWAYS, wifi = false, online = false).allowed)
        assertFalse(ok.copy(mode = ClipMode.OFF).allowed)
        assertFalse("до загрузки настроек и сети ничего не качаем", ClipConditions().allowed)
    }

    private fun plan(drift: Long, advancing: Boolean = true, since: Long = 10_000, correcting: Boolean = false, aligning: Boolean = false) =
        ClipSync.plan(drift, advancing, since, correcting, aligning)

    @Test fun `clip setting survives storage, unknown value means default`() {
        val prefs = androidx.datastore.preferences.core.mutablePreferencesOf()
        assertEquals(ClipMode.WIFI_ONLY, prefs.toSettings().clipMode)
        for (mode in ClipMode.entries) {
            prefs.write(com.volna.music.domain.AppSettings(clipMode = mode))
            assertEquals(mode, prefs.toSettings().clipMode)
        }
        prefs[androidx.datastore.preferences.core.stringPreferencesKey("clip_mode")] = "???"
        assertEquals(ClipMode.WIFI_ONLY, prefs.toSettings().clipMode)
    }

    @Test fun `small drift keeps normal speed`() {
        assertEquals(ClipSync.Plan.Play(1f), plan(0))
        assertEquals(ClipSync.Plan.Play(1f), plan(100))
        assertEquals(ClipSync.Plan.Play(1f), plan(-100))
    }

    @Test fun `medium drift is fixed by speed, with hysteresis`() {
        val ahead = plan(400) as ClipSync.Plan.Play
        val behind = plan(-400) as ClipSync.Plan.Play
        assertTrue(ahead.speed < 1f)
        assertTrue(behind.speed > 1f)
        // начатую подгонку доводим до конца, ниже порога начала — тоже
        assertTrue((plan(80, correcting = true) as ClipSync.Plan.Play).speed < 1f)
        assertEquals(ClipSync.Plan.Play(1f), plan(30, correcting = true))
        assertEquals(ClipSync.MIN_SPEED, ClipSync.speedFor(900))
        assertEquals(ClipSync.MAX_SPEED, ClipSync.speedFor(-900))
    }

    @Test fun `large drift seeks, but not more often than the cooldown`() {
        assertEquals(ClipSync.Plan.Seek, plan(5_000))
        assertEquals(ClipSync.Plan.Seek, plan(-5_000))
        assertEquals(ClipSync.Plan.Play(ClipSync.MAX_SPEED), plan(-5_000, since = 500))
    }

    @Test fun `video ahead right after a seek waits for the sound`() {
        assertEquals(ClipSync.Plan.Hold, plan(700, since = 100, aligning = true))
        assertTrue(plan(-700, since = 100, aligning = true) is ClipSync.Plan.Play)
        assertEquals(ClipSync.Plan.Play(1f), plan(50, since = 100, aligning = true))
    }

    @Test fun `paused audio shows the same place`() {
        assertEquals(ClipSync.Plan.Play(1f), plan(100, advancing = false))
        assertEquals(ClipSync.Plan.Seek, plan(600, advancing = false, since = 0))
        assertEquals(ClipSync.Plan.Seek, plan(-30_000, advancing = false, since = 0))
    }

    @Test fun `many dropped frames in a short window turn the clip off`() {
        val watch = DropWatch(limit = 90, windowMs = 15_000, graceMs = 3_000)
        assertFalse("сразу после перемотки не считаем", watch.add(1_000, 500, sinceSeekMs = 100))
        assertFalse(watch.add(5_000, 45, sinceSeekMs = 5_000))
        assertFalse("старое окно забыто", watch.add(30_000, 45, sinceSeekMs = 30_000))
        assertTrue(watch.add(31_000, 45, sinceSeekMs = 31_000))
    }

    @Test fun `cover scale fills the view and crops the sides of a horizontal clip`() {
        val (sx, sy) = coverScale(1080, 2400, 1280, 720)
        assertEquals("по высоте кадр занимает весь экран", 1f, sy, 1e-4f)
        assertEquals("по ширине выходит за экран", 2400f * 1280 / 720 / 1080, sx, 1e-4f)
        val (lx, ly) = coverScale(2400, 1080, 640, 480)
        assertEquals(1f, lx, 1e-4f)
        assertTrue(ly > 1f)
        assertEquals(1f to 1f, coverScale(0, 0, 1280, 720))
    }

    @Test fun `screens give way to the player only when the clip is on`() {
        assertEquals(1f, screensAlpha(0f, 1f), 1e-4f)
        assertEquals(1f, screensAlpha(1f, 0f), 1e-4f)
        assertEquals(0f, screensAlpha(1f, 1f), 1e-4f)
    }
}
