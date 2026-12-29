@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package com.volna.music.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.volna.music.desktop.debug.DemoMode
import com.volna.music.desktop.di.AppContainer
import com.volna.music.desktop.ui.BackDispatcher
import com.volna.music.desktop.ui.DesktopShortcuts
import com.volna.music.desktop.ui.LyraRoot
import com.volna.music.desktop.ui.NavProbe
import com.volna.music.domain.SettingsRepository
import com.volna.music.ui.navigation.AppNavState
import com.volna.music.ui.navigation.Tab
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.swing.SwingUtilities

/** Знакомство в окне ПК у обновившегося пользователя: клавиши, колесо, Esc; кадры ложатся в build/frames. */
class TourDesktopTest {
    @Test(timeout = 120_000) fun keysAndWheelTurnPagesAndTourClosesOnce() {
        System.setProperty("lyra.demo", "guest")
        System.setProperty("lyra.audio", "null")
        System.setProperty("lyra.tour", "1") // демо-режим иначе считает знакомство пройденным
        val container = AppContainer()
        val prefs = File.createTempFile("tour", ".preferences_pb").apply { delete(); deleteOnExit() }
        container.registry.bind<DataStore<Preferences>> { PreferenceDataStoreFactory.create { prefs } }
        var nav: AppNavState? = null
        NavProbe.listener = { nav = it }
        var scene: ImageComposeScene? = null
        val back = BackDispatcher()
        var frame = 0L
        var time = 0L
        fun ui(block: () -> Unit) = SwingUtilities.invokeAndWait(block)
        fun frames(n: Int = 40) = repeat(n) {
            ui { frame += 50_000_000L; scene!!.render(frame) }
            Thread.sleep(10)
        }
        fun key(k: Key) {
            ui { scene!!.sendKeyEvent(KeyEvent(k, KeyEventType.KeyDown)); scene!!.sendKeyEvent(KeyEvent(k, KeyEventType.KeyUp)) }
            frames()
        }
        fun wheel(y: Float) {
            time += 1000
            ui { scene!!.sendPointerEvent(PointerEventType.Scroll, Offset(800f, 400f), scrollDelta = Offset(0f, y), timeMillis = time) }
            frames()
        }
        fun shot(name: String) = ui {
            frame += 50_000_000L
            val png = scene!!.render(frame).encodeToData(EncodedImageFormat.PNG)!!.bytes
            File("build/frames").apply { mkdirs() }.resolve("$name.png").writeBytes(png)
        }
        try {
            DemoMode.install(container)
            val settings = container.registry.get<SettingsRepository>()
            runBlocking { settings.update { it.copy(onboardingDone = true) } }
            ui { scene = ImageComposeScene(1600, 1000, Density(1.25f)) { LyraRoot(container, back) } }
            var waited = 0
            while (nav == null && waited++ < 100) frames(5)
            frames(80)
            shot("tour-pc-1")
            // горячие клавиши за знакомством не действуют
            ui { DesktopShortcuts.handler!!(DesktopShortcuts.Action.Search) }
            frames()
            assertEquals(Tab.Home, nav!!.tab)
            key(Key.DirectionRight); shot("tour-pc-2")
            key(Key.Enter); shot("tour-pc-3")
            wheel(1f); shot("tour-pc-4")
            wheel(1f); shot("tour-pc-5")
            wheel(-1f)
            key(Key.DirectionLeft)
            ui { assertTrue(back.dispatch()) } // Esc: на страницу назад
            frames()
            repeat(3) { key(Key.Enter) } // со второй по пятую
            assertFalse(settings.settings.value.tourDone)
            key(Key.Enter)
            assertTrue(settings.settings.value.tourDone)
            ui { DesktopShortcuts.handler!!(DesktopShortcuts.Action.Search) }
            frames()
            assertEquals(Tab.Search, nav!!.tab)
        } finally {
            System.clearProperty("lyra.tour")
            NavProbe.listener = null
            ui { scene?.close() }
            container.close()
        }
    }
}
