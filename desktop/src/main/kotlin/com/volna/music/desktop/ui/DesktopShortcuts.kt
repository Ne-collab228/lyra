package com.volna.music.desktop.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type

/** Горячие клавиши окна. Обработчик действий задаёт корень интерфейса, окно только передаёт события. */
object DesktopShortcuts {
    enum class Action { PlayPause, Next, Previous, VolumeUp, VolumeDown, Search, Like }

    @Volatile var handler: ((Action) -> Unit)? = null
    @Volatile var closeToTray: Boolean = false

    /** Space, Ctrl+←/→, Ctrl+↑/↓, Ctrl+F, Ctrl+L. Вызывать из onKeyEvent (после текстовых полей: в них Space и стрелки работают как обычно). */
    fun onKey(e: KeyEvent): Boolean {
        if (e.type != KeyEventType.KeyDown) return false
        val h = handler ?: return false
        val action = when {
            e.key == Key.Spacebar && !e.isCtrlPressed -> Action.PlayPause
            e.isCtrlPressed && e.key == Key.DirectionRight -> Action.Next
            e.isCtrlPressed && e.key == Key.DirectionLeft -> Action.Previous
            e.isCtrlPressed && e.key == Key.DirectionUp -> Action.VolumeUp
            e.isCtrlPressed && e.key == Key.DirectionDown -> Action.VolumeDown
            e.isCtrlPressed && e.key == Key.F -> Action.Search
            e.isCtrlPressed && e.key == Key.L -> Action.Like
            else -> return false
        }
        h(action); return true
    }
}
