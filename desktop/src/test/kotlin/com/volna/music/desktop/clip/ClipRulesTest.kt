package com.volna.music.desktop.clip

import com.volna.music.desktop.RenderMode
import com.volna.music.desktop.platform.ScreenState
import com.volna.music.ui.navigation.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Где и когда клип показывается. */
class ClipRulesTest {
    private fun hidden(
        tour: Boolean = false, onboarding: Boolean = false, graphics: String? = null, lowPower: Boolean = false,
        dark: Boolean = true, playerOpen: Boolean = false, top: Route? = null,
    ) = clipHiddenReason(tour, onboarding, graphics, lowPower, lowPowerAuto = false, dark = dark, playerOpen = playerOpen, top = top)

    @Test fun waveAndLoginHideTheClipUnlessThePlayerIsOpen() {
        assertNull(hidden())
        assertEquals("открыта «Моя волна»", hidden(top = Route.Wave))
        assertEquals("открыт вход", hidden(top = Route.Login))
        assertNull(hidden(top = Route.Wave, playerOpen = true))
        assertNull(hidden(top = Route.Login, playerOpen = true))
        assertNull(hidden(top = Route.Liked))
    }

    @Test fun lightThemeShowsOnlyInThePlayer() {
        assertEquals("светлая тема, полный плеер закрыт", hidden(dark = false))
        assertNull(hidden(dark = false, playerOpen = true))
    }

    @Test fun overlaysGraphicsAndLowPowerHideEverywhere() {
        assertEquals("открыто знакомство", hidden(tour = true, playerOpen = true))
        assertEquals("идёт выбор артистов", hidden(onboarding = true))
        assertEquals("безопасный режим графики", hidden(graphics = "безопасный режим графики", playerOpen = true))
        assertEquals("включена меньшая нагрузка", hidden(lowPower = true, playerOpen = true))
    }

    @Test fun graphicsRulesDoNotDependOnTheEffectsProbe() {
        val real = "AMD Radeon(TM) Graphics"
        assertNull(RenderMode.clipBlocker(software = false, safe = false, gpuSig = real))
        assertEquals("программное рисование", RenderMode.clipBlocker(software = true, safe = false, gpuSig = real))
        assertEquals("безопасный режим графики", RenderMode.clipBlocker(software = false, safe = true, gpuSig = real))
        for (fake in listOf("Microsoft Basic Display Adapter", "$real+RDP", "VMware SVGA 3D", "unknown")) {
            assertEquals(fake, "виртуальный или удалённый видеоадаптер", RenderMode.clipBlocker(software = false, safe = false, gpuSig = fake))
        }
    }

    private class Screen : ScreenState {
        var locked = false
        var off = false
        var covered = false
        var metered = false
        var costAsked = 0
        override fun sessionLocked() = locked
        override fun displayOff() = off
        override fun covered(window: Long) = covered
        override fun meteredNetwork(): Boolean { costAsked++; return metered }
        override fun close() {}
    }

    @Test fun surroundingsStopTheClipAndReleaseItAtOnce() {
        val screen = Screen()
        var now = 0L
        val around = ClipSurroundings(screen, { 1L }) { now }
        assertNull(around.reason())
        screen.locked = true
        assertEquals("компьютер заблокирован", around.reason())
        screen.locked = false
        screen.off = true
        assertEquals("монитор выключен", around.reason())
        screen.off = false
        // переключение окон клип не дёргает: перекрытие должно держаться два опроса
        screen.covered = true
        assertNull(around.reason())
        assertEquals("окно закрыто другим окном", around.reason())
        screen.covered = false
        assertNull(around.reason())
    }

    @Test fun meteredNetworkIsAskedRarely() {
        val screen = Screen().apply { metered = true }
        var now = 0L
        val around = ClipSurroundings(screen, { 1L }) { now }
        repeat(10) { assertEquals("лимитное подключение", around.reason()); now += 2_000 }
        assertEquals(1, screen.costAsked)
        screen.metered = false
        now = 30_000
        assertNull(around.reason())
        assertEquals(2, screen.costAsked)
    }
}
