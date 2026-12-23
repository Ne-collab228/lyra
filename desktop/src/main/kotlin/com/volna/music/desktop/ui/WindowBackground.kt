package com.volna.music.desktop.ui

import java.awt.Color
import java.awt.Component
import java.awt.Container

/**
 * Фон всего дерева окна: сам кадр, rootPane, contentPane и слой Skia.
 *
 * При дробном масштабе Windows высота окна в физических точках не всегда кратна ему (1171 / 1.25 = 936.8):
 * размер содержимого округляется вниз, и нижнюю строку (или правый столбец) холст не закрывает. Там виден
 * фон AWT — по умолчанию светло-серый. Красим его в цвет нижнего края интерфейса.
 */
internal fun paintWindowBackground(root: Component, argb: Int) {
    val color = Color(argb, false)
    fun paint(c: Component) {
        c.background = color
        if (c is Container) c.components.forEach(::paint)
    }
    paint(root)
    root.repaint()
}
