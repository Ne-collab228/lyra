package com.volna.music.desktop.ui

import androidx.compose.runtime.compositionLocalOf

/** Обработчики «назад» (Esc, боковая кнопка мыши, Alt+←): последний зарегистрированный включённый обработчик получает событие первым. */
class BackDispatcher {
    class Entry(val action: () -> Unit)
    private val stack = ArrayList<Entry>()

    fun push(action: () -> Unit): Entry = Entry(action).also { stack.add(it) }
    fun remove(e: Entry) { stack.remove(e) }

    /** true, если событие обработано. */
    fun dispatch(): Boolean {
        val e = stack.lastOrNull() ?: return false
        e.action()
        return true
    }
}

val LocalBackDispatcher = compositionLocalOf { BackDispatcher() }
