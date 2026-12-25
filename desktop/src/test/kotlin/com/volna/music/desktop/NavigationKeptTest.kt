@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.volna.music.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import com.volna.music.desktop.debug.DemoMode
import com.volna.music.desktop.di.AppContainer
import com.volna.music.desktop.ui.BackDispatcher
import com.volna.music.desktop.ui.LyraRoot
import com.volna.music.desktop.ui.NavProbe
import com.volna.music.domain.SettingsRepository
import com.volna.music.domain.ThemeMode
import com.volna.music.ui.navigation.AppNavState
import com.volna.music.ui.navigation.Route
import com.volna.music.ui.navigation.Tab
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import javax.swing.SwingUtilities

/**
 * Всё окно приложения (демо-данные, гость) рисуется без окна в ImageComposeScene. Экраны без панели плеера
 * (вход, «Волна») не должны пересоздавать каркас: иначе стек навигации пропадает.
 */
class NavigationKeptTest {
    @Test(timeout = 120_000) fun loginAndWaveStayOpen() {
        System.setProperty("lyra.demo", "guest")
        System.setProperty("lyra.audio", "null")
        val container = AppContainer()
        var nav: AppNavState? = null
        NavProbe.listener = { nav = it }
        var scene: ImageComposeScene? = null
        var frame = 0L
        fun ui(block: () -> Unit) = SwingUtilities.invokeAndWait(block)
        fun frames(n: Int = 40) = repeat(n) {
            ui { frame += 50_000_000L; scene!!.render(frame) }
            Thread.sleep(10)
        }
        try {
            DemoMode.install(container)
            ui { scene = ImageComposeScene(1600, 1000, Density(1.25f)) { LyraRoot(container, BackDispatcher()) } }
            var waited = 0
            while (nav == null && waited++ < 100) frames(5)
            val first = nav!!
            val settings = container.registry.get<SettingsRepository>()
            for (theme in listOf(ThemeMode.BLACK, ThemeMode.LIGHT)) {
                runBlocking { settings.update { it.copy(theme = theme) } }
                for (route in listOf(Route.Login, Route.Wave)) {
                    for (tab in listOf(Tab.Home, Tab.Profile)) {
                        ui { first.select(tab) }
                        frames()
                        ui { first.push(route) }
                        frames()
                        assertSame("каркас пересоздан: $theme $route", first, nav)
                        assertEquals("$theme $tab", route, nav!!.top)
                        ui { first.back() }
                        frames()
                        assertSame("каркас пересоздан после «назад»: $theme $route", first, nav)
                    }
                }
            }
        } finally {
            NavProbe.listener = null
            ui { scene?.close() }
            container.close()
        }
    }
}
