package com.volna.music.ui.screens.stats

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import com.volna.music.ui.components.pluralRu
import com.volna.music.ui.theme.LocalMotionEnabled
import com.volna.music.ui.theme.Motion
import kotlinx.coroutines.delay

/** «3 ч 12 мин», «12 мин», «45 сек». */
fun formatListening(ms: Long): String {
    val totalMin = ms / 60_000
    val h = totalMin / 60
    val m = totalMin % 60
    return when {
        h > 0 -> "$h ч $m мин"
        totalMin > 0 -> "$m мин"
        ms >= 1000 -> "${ms / 1000} сек"
        else -> "0 мин"
    }
}

fun playsText(n: Int) = "$n ${pluralRu(n, "прослушивание", "прослушивания", "прослушиваний")}"
fun tracksText(n: Int) = "$n ${pluralRu(n, "трек", "трека", "треков")}"
fun artistsText(n: Int) = "$n ${pluralRu(n, "исполнитель", "исполнителя", "исполнителей")}"
fun daysText(n: Int) = "$n ${pluralRu(n, "день", "дня", "дней")}"

/**
 * Прогресс появления 0→1 для счётчиков и графиков. Перезапускается при смене [key] (например, периода),
 * живые обновления данных его не сбрасывают. Без анимаций (системная настройка) — сразу 1.
 */
@Composable
fun rememberReveal(key: Any?, delayMs: Int = 0, durationMs: Int = 1000): State<Float> {
    val enabled = LocalMotionEnabled.current
    val a = remember(key) { Animatable(if (enabled) 0f else 1f) }
    LaunchedEffect(key, enabled) {
        if (!enabled) { a.snapTo(1f); return@LaunchedEffect }
        if (delayMs > 0) delay(delayMs.toLong())
        a.animateTo(1f, tween(durationMs, easing = Motion.Emphasized))
    }
    return a.asState()
}

/** Локальная доля [0..1] общего прогресса [p] для i-го из [n] элементов (каскад с перекрытием). */
fun staggered(p: Float, i: Int, n: Int, spread: Float = 0.5f): Float {
    if (n <= 1) return p
    val start = spread * i / (n - 1)
    return ((p - start) / (1f - spread)).coerceIn(0f, 1f)
}
