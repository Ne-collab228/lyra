@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package com.volna.music.desktop

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Button
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.volna.music.desktop.debug.DemoMode
import com.volna.music.desktop.di.AppContainer
import com.volna.music.desktop.ui.BackDispatcher
import com.volna.music.desktop.ui.DesktopShortcuts
import com.volna.music.desktop.ui.DesktopShortcuts.Action
import com.volna.music.desktop.ui.LyraRoot
import com.volna.music.domain.SettingsRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import javax.swing.SwingUtilities

/** Горячие клавиши при фокусе на элементах интерфейса. События идут как в Window: сначала перехват, потом дерево. */
class ShortcutsTest {
    private val actions = mutableListOf<Action>()
    private var scene: ImageComposeScene? = null
    private var frame = 0L
    private var time = 0L

    @Before fun setUp() {
        DesktopShortcuts.releaseKeys()
        DesktopShortcuts.spaceBlocked = false
        DesktopShortcuts.handler = { actions += it }
    }

    @After fun tearDown() {
        ui { scene?.close() }
        DesktopShortcuts.handler = null
        DesktopShortcuts.spaceBlocked = false
        DesktopShortcuts.releaseKeys()
    }

    private fun ui(block: () -> Unit) = SwingUtilities.invokeAndWait(block)
    private fun frames(n: Int = 10) = repeat(n) {
        ui { frame += 50_000_000L; scene!!.render(frame) }
        Thread.sleep(5)
    }
    private fun show(content: @Composable () -> Unit) {
        ui { scene = ImageComposeScene(400, 400, Density(1f)) { content() } }
        frames()
    }
    private fun click(x: Float, y: Float) {
        for (type in listOf(PointerEventType.Move, PointerEventType.Press, PointerEventType.Release)) {
            time += 20
            ui { scene!!.sendPointerEvent(type, Offset(x, y), timeMillis = time, button = PointerButton.Primary) }
            frames(2)
        }
    }
    private fun send(k: Key, type: KeyEventType, ctrl: Boolean = false, shift: Boolean = false): Boolean {
        var taken = false
        ui {
            val e = KeyEvent(k, type, isCtrlPressed = ctrl, isShiftPressed = shift)
            taken = DesktopShortcuts.onPreviewKey(e)
            if (!taken) scene!!.sendKeyEvent(e)
        }
        frames(2)
        return taken
    }
    private fun press(k: Key, ctrl: Boolean = false, shift: Boolean = false) {
        send(k, KeyEventType.KeyDown, ctrl, shift); send(k, KeyEventType.KeyUp, ctrl, shift)
    }

    @Test(timeout = 60_000) fun spaceAfterMouseClickPausesAndDoesNotPressButton() {
        var clicks = 0
        show { Button({ clicks++ }, Modifier.size(200.dp, 100.dp)) { Text("кнопка") } }
        click(100f, 50f)
        assertEquals(1, clicks)
        // без перехвата пробел нажал бы эту кнопку: фокус после щелчка на ней
        DesktopShortcuts.spaceBlocked = true
        press(Key.Spacebar)
        assertEquals(2, clicks)
        DesktopShortcuts.spaceBlocked = false
        press(Key.Spacebar)
        assertEquals(listOf(Action.PlayPause), actions)
        assertEquals(2, clicks)
        // Enter по-прежнему нажимает кнопку в фокусе
        press(Key.Enter)
        assertEquals(3, clicks)
    }

    @Test(timeout = 60_000) fun heldSpaceTogglesOnce() {
        var clicks = 0
        show { Button({ clicks++ }, Modifier.size(200.dp, 100.dp)) { Text("кнопка") } }
        click(100f, 50f)
        repeat(5) { assertTrue(send(Key.Spacebar, KeyEventType.KeyDown)) }
        assertTrue(send(Key.Spacebar, KeyEventType.KeyUp))
        assertEquals(listOf(Action.PlayPause), actions)
        assertEquals(1, clicks)
        press(Key.Spacebar)
        assertEquals(2, actions.size)
        // потерянное отпускание (окно ушло из фокуса) не съедает следующее нажатие
        send(Key.Spacebar, KeyEventType.KeyDown)
        DesktopShortcuts.releaseKeys()
        press(Key.Spacebar)
        assertEquals(4, actions.size)
    }

    @Test(timeout = 60_000) fun spaceStaysInTextField() {
        val focus = FocusRequester()
        show {
            InterceptPlatformTextInput(textInputCounter) {
                BasicTextField("", {}, Modifier.size(200.dp, 100.dp).focusRequester(focus))
            }
        }
        ui { focus.requestFocus() }
        frames()
        assertEquals(1, DesktopShortcuts.textInputs.get())
        assertFalse(send(Key.Spacebar, KeyEventType.KeyDown))
        assertFalse(send(Key.Spacebar, KeyEventType.KeyUp))
        press(Key.DirectionLeft, ctrl = true)
        assertEquals(emptyList<Action>(), actions)
        press(Key.F, ctrl = true)
        assertEquals(listOf(Action.Search), actions)
    }

    /** Поле в диалоге (название плейлиста): счётчик ввода действует и в его слое. */
    @Test(timeout = 60_000) fun textFieldInDialogIsCounted() {
        val focus = FocusRequester()
        show {
            InterceptPlatformTextInput(textInputCounter) {
                Dialog(onDismissRequest = {}) { BasicTextField("", {}, Modifier.size(200.dp, 100.dp).focusRequester(focus)) }
            }
        }
        ui { focus.requestFocus() }
        frames()
        assertFalse(send(Key.Spacebar, KeyEventType.KeyDown))
        assertEquals(emptyList<Action>(), actions)
    }

    @Test(timeout = 60_000) fun dialogButtonIsNotPressedBySpace() {
        var clicks = 0
        val focus = FocusRequester()
        show { Dialog(onDismissRequest = {}) { Button({ clicks++ }, Modifier.focusRequester(focus)) { Text("кнопка") } } }
        ui { focus.requestFocus() }
        frames()
        press(Key.Spacebar)
        assertEquals(0, clicks)
        assertEquals(listOf(Action.PlayPause), actions)
        press(Key.Enter)
        assertEquals(1, clicks)
    }

    @Test(timeout = 60_000) fun ctrlShortcutsWorkWithFocusOnSliderNextToButtons() {
        val focus = FocusRequester()
        var value = 0.5f
        show {
            Column {
                Button({}) { Text("a") }
                Slider(value, { value = it }, Modifier.size(200.dp, 40.dp).focusRequester(focus))
                Button({}) { Text("b") }
            }
        }
        ui { focus.requestFocus() }
        frames()
        for (k in listOf(Key.DirectionRight, Key.DirectionLeft, Key.DirectionUp, Key.DirectionDown)) press(k, ctrl = true)
        press(Key.L, ctrl = true)
        assertEquals(listOf(Action.Next, Action.Previous, Action.VolumeUp, Action.VolumeDown, Action.Like), actions)
        assertEquals(0.5f, value)
    }

    @Test(timeout = 60_000) fun modifiedSpaceDoesNotPause() {
        show { Text("пусто") }
        press(Key.Spacebar, shift = true)
        press(Key.Spacebar, ctrl = true)
        assertEquals(emptyList<Action>(), actions)
    }

    /** Настоящий корень интерфейса: выбор артистов блокирует пробел, после него пробел снова ставит паузу. */
    @Test(timeout = 120_000) fun rootBlocksSpaceDuringOnboarding() {
        System.setProperty("lyra.demo", "guest")
        System.setProperty("lyra.audio", "null")
        val container = AppContainer()
        // свой файл настроек: общий может быть ещё занят контейнером другого теста
        val prefs = File.createTempFile("keys", ".preferences_pb").apply { delete(); deleteOnExit() }
        container.registry.bind<DataStore<Preferences>> { PreferenceDataStoreFactory.create { prefs } }
        try {
            DemoMode.install(container)
            val settings = container.registry.get<SettingsRepository>()
            runBlocking { settings.update { it.copy(onboardingDone = false, tourDone = true) } }
            DesktopShortcuts.handler = null
            ui { scene = ImageComposeScene(1600, 1000, Density(1.25f)) { LyraRoot(container, BackDispatcher()) } }
            var waited = 0
            while (DesktopShortcuts.handler == null && waited++ < 100) frames(5)
            frames(40)
            assertTrue(DesktopShortcuts.spaceBlocked)
            runBlocking { settings.update { it.copy(onboardingDone = true) } }
            waited = 0
            while (DesktopShortcuts.spaceBlocked && waited++ < 100) frames(5)
            assertFalse(DesktopShortcuts.spaceBlocked)
        } finally {
            ui { scene?.close(); scene = null }
            container.close()
        }
    }
}
