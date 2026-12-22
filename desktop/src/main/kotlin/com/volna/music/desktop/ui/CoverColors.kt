package com.volna.music.desktop.ui

import androidx.core.graphics.ColorUtils

/**
 * Замена androidx.palette: из пикселей (ARGB) выбирает «доминирующий» цвет (самый частый в квантованной сетке 4 бита на канал)
 * и «живой» (наибольшая насыщенность × яркость среди заметных групп). Для подсветки интерфейса точности Palette не нужно.
 */
fun coverColors(pixels: IntArray): Pair<Int, Int> {
    if (pixels.isEmpty()) return 0xFF223344.toInt() to 0xFF223344.toInt()
    class Bin(var n: Int = 0, var r: Long = 0, var g: Long = 0, var b: Long = 0)
    val bins = HashMap<Int, Bin>()
    for (p in pixels) {
        if (p ushr 24 < 128) continue
        val key = ((p shr 20) and 0xF shl 8) or ((p shr 12) and 0xF shl 4) or ((p shr 4) and 0xF)
        val bin = bins.getOrPut(key) { Bin() }
        bin.n++; bin.r += (p shr 16) and 0xFF; bin.g += (p shr 8) and 0xFF; bin.b += p and 0xFF
    }
    if (bins.isEmpty()) return 0xFF223344.toInt() to 0xFF223344.toInt()
    fun color(b: Bin) = (0xFF shl 24) or ((b.r / b.n).toInt() shl 16) or ((b.g / b.n).toInt() shl 8) or (b.b / b.n).toInt()
    val dominant = bins.values.maxBy { it.n }
    val minCount = (pixels.size * 0.01).toInt().coerceAtLeast(1)
    val hsl = FloatArray(3)
    val vibrant = bins.values.filter { it.n >= minCount }.maxByOrNull {
        ColorUtils.colorToHSL(color(it), hsl)
        val light = 1f - kotlin.math.abs(hsl[2] - 0.5f) * 2f
        hsl[1] * light * (1f + kotlin.math.ln(it.n.toFloat()) / 10f)
    } ?: dominant
    return color(dominant) to color(vibrant)
}
