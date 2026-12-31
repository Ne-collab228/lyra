package com.volna.music.desktop.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type

/** Горячие клавиши окна. Обработчик действий задаёт корень интерфейса, окно только передаёт события. */
object DesktopShortcuts {
    enum class Action { PlayPause, Next, Previous, VolumeUp, VolumeDown, Search, Like }

    @Volatile var handler: ((Action) -> Unit)? = null
    @Volatile var closeToTray: Boolean = false

    /** Сколько полей ввода сейчас держат сессию ввода (фокус в поле). Пока >0, клавиши текста не перехватываются. */
    val textInputs = java.util.concurrent.atomic.AtomicInteger(0)

    /** Пробел паузой не управляет: открыто знакомство или выбор артистов. Задаёт корень интерфейса. */
    @Volatile var spaceBlocked: Boolean = false

    /** Судьба удерживаемого пробела: null — не нажат, true — забран под паузу, false — отдан интерфейсу. */
    private var spaceTaken: Boolean? = null

    /** Окно потеряло фокус: отпускания клавиши оно уже не получит. */
    fun releaseKeys() { spaceTaken = null }

    /**
     * Space, Ctrl+←/→, Ctrl+↑/↓, Ctrl+F, Ctrl+L. Вызывать из onPreviewKeyEvent, то есть до дерева: кнопка после
     * щелчка мышью держит фокус и забрала бы пробел себе, ползунок и переход фокуса забрали бы стрелки.
     * В полях ввода действует только Ctrl+F.
     */
    fun onPreviewKey(e: KeyEvent): Boolean {
        if (e.key == Key.Spacebar) return onSpace(e)
        if (e.type != KeyEventType.KeyDown) return false
        val h = handler ?: return false
        val action = when {
            e.isCtrlPressed && e.key == Key.DirectionRight -> Action.Next
            e.isCtrlPressed && e.key == Key.DirectionLeft -> Action.Previous
            e.isCtrlPressed && e.key == Key.DirectionUp -> Action.VolumeUp
            e.isCtrlPressed && e.key == Key.DirectionDown -> Action.VolumeDown
            e.isCtrlPressed && e.key == Key.F -> Action.Search
            e.isCtrlPressed && e.key == Key.L -> Action.Like
            else -> return false
        }
        // в поле ввода Ctrl+стрелки и Ctrl+L остаются редактированием текста; Ctrl+F работает везде
        if (textInputs.get() > 0 && action != Action.Search) return false
        h(action); return true
    }

    /**
     * Пробел без модификаторов. Решение принимается на первом нажатии и действует до отпускания: автоповтор не
     * переключает паузу снова, а отпускание достаётся тому же, кому и нажатие (кнопка щёлкает именно по нему).
     */
    private fun onSpace(e: KeyEvent): Boolean = when (e.type) {
        KeyEventType.KeyDown -> spaceTaken ?: run {
            val h = handler
            val take = h != null && !spaceBlocked && !com.volna.music.ui.season.LaunchPromptState.visible && textInputs.get() == 0 &&
                !e.isCtrlPressed && !e.isAltPressed && !e.isShiftPressed && !e.isMetaPressed
            spaceTaken = take
            if (take) h?.invoke(Action.PlayPause)
            take
        }
        KeyEventType.KeyUp -> (spaceTaken == true).also { spaceTaken = null }
        else -> false
    }
}
