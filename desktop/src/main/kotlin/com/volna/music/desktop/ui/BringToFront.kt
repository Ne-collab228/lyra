package com.volna.music.desktop.ui

import java.awt.Window

/**
 * Вывести окно поверх остальных (повторный щелчок по ярлыку, открытие из трея). Одного toFront мало: фоновому процессу
 * Windows может не отдать передний план, и окно осталось бы позади. Кратковременное «поверх всех окон» поднимает его
 * в любом случае; фокус достаётся, если разрешение передала вторая копия (см. SingleInstanceImpl).
 */
internal fun bringToFront(window: Window) {
    val onTop = window.isAlwaysOnTop
    window.isAlwaysOnTop = true
    window.isAlwaysOnTop = onTop
    window.toFront()
    window.requestFocus()
}
