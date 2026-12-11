package com.volna.music.wave.core

import java.util.Calendar
import java.util.TimeZone

/** Контекстная корзина 1..8 = время суток (ночь/утро/день/вечер) × (будни/выходные). 0 — глобальная. */
fun ctxBucketOf(timeMs: Long, zone: TimeZone = TimeZone.getDefault()): Int {
    val cal = Calendar.getInstance(zone).apply { timeInMillis = timeMs }
    val h = cal.get(Calendar.HOUR_OF_DAY)
    val part = when { h < 6 -> 0; h < 12 -> 1; h < 18 -> 2; else -> 3 }
    val dow = cal.get(Calendar.DAY_OF_WEEK)
    val weekend = if (dow == Calendar.SATURDAY || dow == Calendar.SUNDAY) 1 else 0
    return 1 + part + 4 * weekend
}
