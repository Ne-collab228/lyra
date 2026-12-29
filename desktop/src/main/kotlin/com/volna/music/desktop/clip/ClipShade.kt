package com.volna.music.desktop.clip

import kotlin.math.ceil

/**
 * Яркость клипа для затемнения: наибольшая за последние [spanMs] видео, ступенями по 0,05. Светлый кадр учитывается
 * сразу, затемнение слабеет только после пары секунд темноты: стробоскоп и монтажные склейки не дают мигания.
 */
internal class BrightnessWindow(private val spanMs: Long = 2_000) {
    private val samples = ArrayDeque<Pair<Long, Float>>()

    fun add(ptsMs: Long, level: Float): Float {
        // переход назад (перемотка, повтор по кругу): прежние замеры не в счёт
        if (samples.isNotEmpty() && ptsMs < samples.last().first) samples.clear()
        samples.addLast(ptsMs to level)
        while (samples.first().first < ptsMs - spanMs) samples.removeFirst()
        return (ceil(samples.maxOf { it.second } * 20f - 0.001f) / 20f).coerceIn(0f, 1f)
    }
}

/**
 * Плотность чёрного поверх клипа яркости [level]: фон под текстом получается не светлее [limit] (столько же, сколько на белом
 * кадре), но не прозрачнее [floor]. Белый кадр — `1 - limit`, тёмный — [floor].
 */
fun clipShade(level: Float, limit: Float, floor: Float): Float = (1f - limit / level.coerceAtLeast(0.01f)).coerceIn(floor, 1f - limit)
