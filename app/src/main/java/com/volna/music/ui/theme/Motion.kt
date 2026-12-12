package com.volna.music.ui.theme

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * Единое место для длительностей, кривых и пружин интерфейса. Стиль — спокойный:
 * плавное замедление в конце, почти без перелётов. Не заводите числа в экранах — берите отсюда.
 */
object Motion {
    // ── длительности, мс ──
    const val Fast = 140          // нажатие, переключатели, мелкие иконки
    const val Short = 220         // иконки, чипы, подписи
    const val Medium = 320        // переходы экранов, появление карточек
    const val Long = 480          // крупные элементы, обложки
    const val Ambient = 700       // смена цветов фона/акцента
    const val Progress = 500      // сглаживание полосы прогресса между тиками плеера

    // ── каскад ──
    const val Stagger = 45        // шаг задержки между соседними элементами
    const val StaggerMax = 8      // дальше этого индекса задержка не растёт
    const val CascadeShift = 20   // dp: на сколько элемент «подъезжает» снизу

    // ── кривые ──
    /** Основная: быстрый старт, долгое мягкое замедление. */
    val Emphasized = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val Decelerate = CubicBezierEasing(0f, 0f, 0f, 1f)
    val Accelerate = CubicBezierEasing(0.3f, 0f, 1f, 1f)

    // ── пружины ──
    /** Раскрытие полноэкранного плеера. */
    fun <T> playerOpen(): SpringSpec<T> = spring(dampingRatio = 0.9f, stiffness = 330f)
    /** Закрытие плеера (чуть быстрее). */
    fun <T> playerClose(): SpringSpec<T> = spring(dampingRatio = 0.95f, stiffness = 420f)
    /** Нажатие/отпускание. */
    fun <T> press(): SpringSpec<T> = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 700f)
    /** «Pop» сердечка и подобных. */
    fun <T> pop(): SpringSpec<T> = spring(dampingRatio = 0.42f, stiffness = Spring.StiffnessMedium)

    // ── параметры ──
    const val PressScale = 0.96f

    /** Масштаб системной настройки «Удалить анимации» (0 — анимаций нет). */
    fun systemScale(context: Context): Float = runCatching {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    }.getOrDefault(1f)
}

/** false — пользователь отключил анимации в системе («Удалить анимации» / масштаб 0). Бесконечные циклы не запускаем. */
val LocalMotionEnabled = compositionLocalOf { true }

@Composable
fun rememberMotionEnabled(): Boolean {
    val context = LocalContext.current
    return remember { Motion.systemScale(context) > 0f }
}
