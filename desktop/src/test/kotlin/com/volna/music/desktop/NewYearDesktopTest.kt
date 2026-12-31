@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package com.volna.music.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.volna.music.desktop.debug.DemoMode
import com.volna.music.desktop.debug.DemoMusic
import com.volna.music.desktop.di.AppContainer
import com.volna.music.desktop.ui.BackDispatcher
import com.volna.music.desktop.ui.LocalDesktopContainer
import com.volna.music.desktop.ui.LyraRoot
import com.volna.music.desktop.ui.NavProbe
import com.volna.music.domain.QueueSource
import com.volna.music.domain.SettingsRepository
import com.volna.music.domain.ThemeMode
import com.volna.music.ui.components.DesktopMotion
import com.volna.music.ui.navigation.AppNavState
import com.volna.music.ui.navigation.Tab
import com.volna.music.ui.season.SeasonSnow
import com.volna.music.ui.theme.VolnaTheme
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.management.ManagementFactory
import javax.swing.SwingUtilities

/** Новогоднее оформление в окне ПК: снег стоит, когда не должен идти; кадры ложатся в build/frames/new-year. */
class NewYearDesktopTest {
    private var scene: ImageComposeScene? = null
    private var frame = 0L
    private var time = 0L
    private fun ui(block: () -> Unit) = SwingUtilities.invokeAndWait(block)
    private fun frames(n: Int = 30) = repeat(n) {
        ui { frame += 50_000_000L; scene!!.render(frame) }
        Thread.sleep(12)
    }
    private fun png(): ByteArray {
        var bytes = ByteArray(0)
        ui { frame += 50_000_000L; bytes = scene!!.render(frame).encodeToData(EncodedImageFormat.PNG)!!.bytes }
        return bytes
    }
    private fun shot(name: String) = File("build/frames/new-year").apply { mkdirs() }.resolve("$name.png").writeBytes(png())

    private fun container(): AppContainer {
        System.setProperty("lyra.demo", "guest")
        System.setProperty("lyra.audio", "null")
        val c = AppContainer()
        val prefs = File.createTempFile("newyear", ".preferences_pb").apply { delete(); deleteOnExit() }
        c.registry.bind<DataStore<Preferences>> { PreferenceDataStoreFactory.create { prefs } }
        return c
    }

    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @Test(timeout = 120_000) fun snowMovesOnlyWhenAllowed() {
        val c = container()
        val owner = Owner().apply { registry.currentState = Lifecycle.State.RESUMED }
        fun moves(): Boolean {
            frames(10)
            val first = png()
            Thread.sleep(150)
            frames(15)
            return !first.contentEquals(png())
        }
        try {
            ui {
                scene = ImageComposeScene(800, 500, Density(1f)) {
                    CompositionLocalProvider(LocalDesktopContainer provides c, androidx.compose.ui.platform.LocalContext provides c.context, LocalLifecycleOwner provides owner) {
                        VolnaTheme(ThemeMode.BLACK, festive = true) { Box(Modifier.fillMaxSize()) { SeasonSnow() } }
                    }
                }
            }
            assertTrue("снег не идёт", moves())
            // «меньшая нагрузка» и спрятанное окно: слоя нет, кадр пустой и неизменный
            DesktopMotion.still = true
            assertFalse("идёт при меньшей нагрузке", moves())
            val bare = png() // только фон окна
            DesktopMotion.still = false
            assertTrue(moves())
            ui { owner.registry.currentState = Lifecycle.State.CREATED }
            assertFalse("идёт в невидимом окне", moves())
            assertTrue("снежинки остались на месте", bare.contentEquals(png()))
        } finally {
            DesktopMotion.still = false
            ui { scene?.close() }
            c.close()
        }
    }

    /** Стоимость одного кадра одного только снега программной отрисовкой (без видеокарты — оценка сверху). */
    @Test(timeout = 120_000) fun snowLoad() {
        val c = container()
        val bean = ManagementFactory.getThreadMXBean()
        fun cost(snow: Boolean): Double {
            var ms = 0.0
            val owner = Owner().apply { registry.currentState = Lifecycle.State.RESUMED }
            ui {
                val s = ImageComposeScene(1600, 1000, Density(1.25f)) {
                    CompositionLocalProvider(LocalDesktopContainer provides c, androidx.compose.ui.platform.LocalContext provides c.context, LocalLifecycleOwner provides owner) {
                        VolnaTheme(ThemeMode.BLACK, festive = snow) { Box(Modifier.fillMaxSize()) { SeasonSnow() } }
                    }
                }
                var t = 0L
                repeat(60) { t += 33_000_000L; s.render(t) }
                val start = bean.currentThreadCpuTime
                val wall = System.nanoTime()
                repeat(300) { t += 33_000_000L; s.render(t).close() }
                ms = (System.nanoTime() - wall) / 1e6 / 300
                println("new-year load: snow=$snow cpu=${(bean.currentThreadCpuTime - start) / 1e6 / 300} ms/frame, wall=$ms ms/frame")
                s.close()
            }
            return ms
        }
        try {
            val with = cost(true)
            val without = cost(false)
            File("build/frames/new-year").apply { mkdirs() }.resolve("load.txt").writeText("с оформлением $with мс/кадр, без $without мс/кадр (1600x1000, программно)\n")
        } finally {
            c.close()
        }
    }

    @Test(timeout = 180_000) fun framesAndPrompt() {
        System.setProperty("lyra.newYear", "1") // демо-режим иначе считает вопрос заданным
        val c = container()
        var nav: AppNavState? = null
        NavProbe.listener = { nav = it }
        fun labels(): List<Pair<String, androidx.compose.ui.geometry.Rect>> {
            val found = ArrayList<Pair<String, androidx.compose.ui.geometry.Rect>>()
            fun walk(n: SemanticsNode) {
                val texts = n.config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty()
                (texts + n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()).forEach { found += it to n.boundsInRoot }
                n.children.forEach(::walk)
            }
            ui { scene!!.semanticsOwners.forEach { walk(it.unmergedRootSemanticsNode) } }
            return found
        }
        fun click(label: String) {
            val at = labels().first { it.first == label }.second.center
            for (type in listOf(PointerEventType.Move, PointerEventType.Press, PointerEventType.Release)) {
                time += 20
                ui { scene!!.sendPointerEvent(type, at, timeMillis = time, button = PointerButton.Primary) }
                frames(2)
            }
            time += 20
            ui { scene!!.sendPointerEvent(PointerEventType.Move, Offset(1f, 1f), timeMillis = time) }
            frames()
        }
        try {
            DemoMode.install(c)
            val settings = c.registry.get<SettingsRepository>()
            runBlocking { settings.update { it.copy(onboardingDone = true, tourDone = true) } }
            ui { scene = ImageComposeScene(1600, 1000, Density(1.25f)) { LyraRoot(c, BackDispatcher()) } }
            var waited = 0
            while (nav == null && waited++ < 100) frames(5)
            frames(60)
            shot("pc-prompt-dark")
            runBlocking { settings.update { it.copy(theme = ThemeMode.LIGHT) } }
            frames(40)
            shot("pc-prompt-light")
            click("Включить")
            assertTrue(settings.settings.value.newYear)
            assertTrue(settings.settings.value.newYearAsked)
            assertEquals(ThemeMode.LIGHT, settings.settings.value.theme)
            assertFalse(labels().any { it.first == "Не сейчас" })

            c.player.playQueue(DemoMusic().allTracks.take(8), 0, QueueSource.Other)
            waited = 0
            while (c.player.state.value.current == null && waited++ < 100) frames(5)
            for ((theme, suffix) in listOf(ThemeMode.LIGHT to "light", ThemeMode.BLACK to "dark", ThemeMode.AURA to "aura")) {
                runBlocking { settings.update { it.copy(theme = theme) } }
                ui { nav!!.select(Tab.Home) }
                frames(60)
                shot("pc-home-$suffix")
                ui { nav!!.select(Tab.Profile) }
                frames(40)
                shot("pc-settings-$suffix")
                var tries = 0
                while (tries++ < 40 && labels().none { it.first == "Новогоднее оформление" && it.second.center.y in 100f..700f }) {
                    time += 100
                    ui { scene!!.sendPointerEvent(PointerEventType.Scroll, Offset(800f, 500f), scrollDelta = Offset(0f, 1f), timeMillis = time) }
                    frames(2)
                }
                frames(30)
                assertTrue("нет переключателя", labels().any { it.first == "Новогоднее оформление" })
                shot("pc-settings-toggle-$suffix")
                click("Открыть плеер")
                frames(40)
                shot("pc-player-$suffix")
                click("Свернуть плеер")
            }
            ui { nav!!.select(Tab.Collection) }
            frames(40)
            shot("pc-collection-aura")
            // выключили — всё как было
            runBlocking { settings.update { it.copy(newYear = false) } }
            ui { nav!!.select(Tab.Home) }
            frames(40)
            shot("pc-home-off")
            assertEquals(ThemeMode.AURA, settings.settings.value.theme)
        } finally {
            System.clearProperty("lyra.newYear")
            NavProbe.listener = null
            ui { scene?.close() }
            c.close()
        }
    }
}
