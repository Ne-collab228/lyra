package com.volna.music.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import com.volna.music.ui.theme.LocalMotionEnabled
import com.volna.music.ui.theme.Motion
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.sin

/** Ключи каскадов, которые уже проигрались в этой сессии: повторно (при прокрутке, возврате на экран) не анимируем. */
object MotionSeen {
    private val keys = LinkedHashSet<String>()
    @Synchronized fun contains(key: String) = key in keys
    @Synchronized fun add(key: String) {
        keys.add(key)
        if (keys.size > 400) keys.remove(keys.first())
    }
    @Synchronized fun clear() = keys.clear()
}

/**
 * Каскадное появление при первой загрузке: прозрачность 0→1 и подъём снизу, задержка зависит от [index].
 * Для одного [key] проигрывается один раз за сессию. Только graphicsLayer — без перекомпозиций.
 */
fun Modifier.cascadeIn(key: String, index: Int, shiftDp: Float = Motion.CascadeShift.toFloat()): Modifier = composed {
    val enabled = LocalMotionEnabled.current
    val skip = remember(key) { !enabled || MotionSeen.contains(key) }
    val p = remember(key) { Animatable(if (skip) 1f else 0f) }
    if (!skip) {
        LaunchedEffect(key) {
            MotionSeen.add(key)
            delay(index.coerceIn(0, Motion.StaggerMax) * Motion.Stagger.toLong())
            p.animateTo(1f, tween(Motion.Medium, easing = Motion.Decelerate))
        }
    }
    graphicsLayer {
        val v = p.value
        if (v < 1f) {
            alpha = v
            translationY = (1f - v) * shiftDp.dp.toPx()
        }
    }
}

/** То же, но проигрывается при каждом появлении в композиции (содержимое шторок и меню). */
fun Modifier.staggerIn(index: Int): Modifier = composed {
    val enabled = LocalMotionEnabled.current
    val p = remember { Animatable(if (enabled) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (!enabled) return@LaunchedEffect
        delay(index.coerceIn(0, Motion.StaggerMax) * 30L + 60L)
        p.animateTo(1f, tween(Motion.Medium, easing = Motion.Decelerate))
    }
    graphicsLayer {
        val v = p.value
        if (v < 1f) {
            alpha = v
            translationY = (1f - v) * 14.dp.toPx()
        }
    }
}

/** Появление диалога: лёгкий масштаб 0.92→1 и проявление. */
fun Modifier.popIn(): Modifier = composed {
    val enabled = LocalMotionEnabled.current
    val p = remember { Animatable(if (enabled) 0f else 1f) }
    LaunchedEffect(Unit) { if (enabled) p.animateTo(1f, tween(Motion.Short, easing = Motion.Decelerate)) }
    graphicsLayer {
        val v = p.value
        val s = 0.92f + 0.08f * v
        scaleX = s; scaleY = s; alpha = v
    }
}

/** Встряхивание по горизонтали при каждом изменении [trigger] (кроме первой композиции). */
fun Modifier.shakeOn(trigger: Any?, amplitudeDp: Float = 7f): Modifier = composed {
    val enabled = LocalMotionEnabled.current
    val p = remember { Animatable(1f) }
    val first = remember { booleanArrayOf(true) }
    LaunchedEffect(trigger) {
        if (first[0]) { first[0] = false; return@LaunchedEffect }
        if (!enabled) return@LaunchedEffect
        p.snapTo(0f)
        p.animateTo(1f, tween(420, easing = LinearEasing))
    }
    graphicsLayer {
        val v = p.value
        if (v < 1f) translationX = (sin(v * PI.toFloat() * 5f) * (1f - v) * amplitudeDp).dp.toPx()
    }
}

/**
 * Прогресс, сглаженный между тиками плеера (позиция обновляется дискретно). Читайте значение в draw/graphicsLayer.
 */
@Composable
fun rememberSmoothProgress(target: Float): State<Float> =
    // desktop: позиция приходит 4 раза в секунду (сдвиг меньше пикселя), а анимация между тиками держала окно в перерисовке на каждом кадре
    if (com.volna.music.ui.LocalDesktopUi.current) androidx.compose.runtime.rememberUpdatedState(target.coerceIn(0f, 1f))
    else animateFloatAsState(target.coerceIn(0f, 1f), tween(Motion.Progress, easing = LinearEasing), label = "smoothProgress")

/** Доля 0..1 от общего прогресса [e], в которой элемент «проявляется» между [from] и [to]. */
fun stageOf(e: Float, from: Float, to: Float): Float = ((e - from) / (to - from)).coerceIn(0f, 1f)

/** Проявление дочернего элемента плеера по мере раскрытия: alpha и подъём снизу. */
fun Modifier.revealWith(expansion: () -> Float, from: Float, to: Float, shiftDp: Float = 36f): Modifier =
    graphicsLayer {
        val p = stageOf(expansion(), from, to)
        if (p < 1f) {
            alpha = p
            translationY = (1f - p) * shiftDp.dp.toPx()
        }
    }
