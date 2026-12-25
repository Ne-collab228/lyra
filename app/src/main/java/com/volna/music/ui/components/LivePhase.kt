package com.volna.music.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.volna.music.ui.theme.LocalMotionEnabled
import com.volna.music.ui.theme.Motion
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private const val TWO_PI = (2.0 * PI).toFloat()

/** Скорость «дыхания» блока волны, рад/с: в паузе почти неподвижно, во время игры заметно живее. */
private const val SpeedIdle = 0.22f
private const val SpeedPlaying = 0.65f

/** Акцентные цвета текущей обложки (яркие, для блока «Моя волна»). null — трека нет. */
@Immutable
data class CoverAccent(val primary: Color, val secondary: Color)

val LocalCoverAccent = compositionLocalOf<CoverAccent?> { null }

/** Фаза, интегрируемая по часам бесконечной анимации: значение читается (и считается) в draw-блоках. */
private class IntegratedPhase(private val speed: State<Float>) : State<Float> {
    var clock: State<Float> = mutableFloatStateOf(0f)
    private var last = Float.NaN
    private var acc = 0f
    override val value: Float
        get() {
            val t = clock.value
            if (!last.isNaN() && t > last) acc = (acc + (t - last) * speed.value) % TWO_PI
            last = t
            return acc
        }
}

/** true, пока приложение на экране (lifecycle ≥ STARTED): в фоне бесконечные анимации не крутят кадры. */
@Composable
fun rememberAppStarted(): Boolean {
    val owner = LocalLifecycleOwner.current
    var started by remember(owner) { mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, _ -> started = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }
        owner.lifecycle.addObserver(obs)
        started = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    return started
}

/**
 * Фаза «живого» объекта (радианы, 0..2π, бесшовная). Скорость плавно меняется между паузой и игрой —
 * фаза интегрируется, поэтому при смене скорости нет скачков. Часы — обычная бесконечная анимация
 * (не блокирует idle в тестах); читать значение только в draw/graphicsLayer.
 */
/**
 * Только desktop: частота кадров декоративных анимаций. Окно в фокусе — 30, видно, но не в фокусе — 8.
 * Задаёт окно; на Android не используется (там всё как раньше).
 */
object DesktopMotion {
    var fps by mutableStateOf(30)

    /** «Меньше нагрузки»: фоновые картинки стоят неподвижным кадром, бегущие строки и мерцание загрузки выключены. */
    var still by mutableStateOf(false)
}

/**
 * Пауза до следующей отметки общего такта декоративных анимаций. Отметки общие для всех часов, поэтому независимые
 * анимации просят один и тот же кадр, а не каждая свой. 2 мс — допуск на таймер, проснувшийся чуть раньше отметки.
 */
fun decorativeDelayMs(nowNanos: Long, fps: Int): Long {
    val period = 1_000_000_000L / fps.coerceIn(1, 60)
    val next = (Math.floorDiv(nowNanos + 2_000_000L, period) + 1) * period
    return (next - nowNanos + 999_999) / 1_000_000
}

/**
 * Только desktop: часы декоративной анимации. Идут, пока [run] (играет музыка) и приложение на экране, и обновляются
 * не чаще [DesktopMotion.fps] раз в секунду; в простое кадры не запрашиваются вовсе. Время не прыгает после паузы.
 */
@Composable
fun rememberThrottledClock(run: Boolean): State<Float> {
    val t = remember { mutableFloatStateOf(0f) }
    androidx.compose.runtime.LaunchedEffect(run) {
        if (!run) return@LaunchedEffect
        var last = 0L
        while (true) {
            androidx.compose.runtime.withFrameNanos { now ->
                if (last == 0L) last = now
                else {
                    t.floatValue = (t.floatValue + (now - last) / 1e9f) % 3600f
                    last = now
                }
            }
            kotlinx.coroutines.delay(decorativeDelayMs(System.nanoTime(), DesktopMotion.fps))
        }
    }
    return t
}

@Composable
fun rememberLivePhase(playing: Boolean): State<Float> {
    val frozen = LocalWaveFrozenTime.current
    val motion = LocalMotionEnabled.current
    if (frozen != null) return remember(frozen) { mutableFloatStateOf(frozen) }
    if (!motion) return remember { mutableFloatStateOf(0.8f) }
    val speed = animateFloatAsState(if (playing) SpeedPlaying else SpeedIdle, tween(1800), label = "liveSpeed")
    val started = rememberAppStarted()
    // В фоне часы не создаются вовсе: ни кадров, ни перерисовки (фаза просто стоит).
    val desktop = com.volna.music.ui.LocalDesktopUi.current
    val clock: State<Float> = if (desktop) {
        // desktop: без музыки фаза стоит (ноль кадров), с музыкой идёт не быстрее 30 к/с; «меньше нагрузки» — стоит всегда
        rememberThrottledClock(started && playing && !DesktopMotion.still)
    } else if (started) {
        rememberInfiniteTransition(label = "liveClock").animateFloat(
            0f, 3600f, infiniteRepeatable(tween(3_600_000, easing = LinearEasing), RepeatMode.Restart), label = "liveClockT",
        )
    } else remember { mutableFloatStateOf(0f) }
    // Один интегратор на всё время жизни: переключение часов (фон/передний план) не сбрасывает накопленную фазу.
    return remember(speed) { IntegratedPhase(speed) }.also { it.clock = clock }
}

internal val ZeroBoost: () -> Float = { 0f }

private val Pink = Color(0xFFFF5FA2)
private val Orange = Color(0xFFFF9F43)
private val Teal = Color(0xFF2EE6C5)
private val Violet = Color(0xFF8B7CFF)

/**
 * Живые «блобы»: четыре мягких цветовых пятна плывут по траекториям Лиссажу (целые кратности — цикл бесшовный)
 * и дышат. Играет волна — пятна подкрашиваются цветами обложки текущего трека (плавно, [Motion.Ambient]).
 * Рисуется одним drawBehind без аллокаций компоновки; без размытия.
 */
@Composable
fun WaveBlobs(
    playing: Boolean,
    phase: State<Float>,
    modifier: Modifier = Modifier,
    accent: CoverAccent? = LocalCoverAccent.current,
    /** Играет ли именно волна: цвет обложки показываем и на паузе (карточка «помнит» трек), без волны — фирменные цвета. */
    tinted: Boolean = playing,
    /** Короткий всплеск активности (реакция на лайк), 0..1; читается в draw. */
    boost: () -> Float = ZeroBoost,
) {
    val tintTarget = if (tinted && accent != null) 0.8f else 0f
    val tint by animateFloatAsState(tintTarget, tween(Motion.Ambient), label = "blobTint")
    val a1 by animateColorAsState(accent?.primary ?: Pink, tween(Motion.Ambient), label = "blobA1")
    val a2 by animateColorAsState(accent?.secondary ?: Orange, tween(Motion.Ambient), label = "blobA2")
    val energy by animateFloatAsState(if (playing) 1f else 0f, tween(1200), label = "blobEnergy")
    val ph = phase
    Box(
        modifier.drawBehind {
            val w = size.width
            val h = size.height
            val p = ph.value
            val t = tint
            val c0 = lerp(Pink, a1, t)
            val c1 = lerp(Orange, a2, t)
            val c2 = lerp(Teal, a2, t * 0.5f)
            val c3 = lerp(Violet, a1, t * 0.7f)
            val bst = boost()
            val breathe = (1f + (0.04f + 0.05f * energy) * sin(p * 3f)) * (1f + 0.18f * bst)
            fun blob(color: Color, fx: Int, fy: Int, px: Float, py: Float, rx: Float, ry: Float, r: Float, a: Float) {
                val c = Offset(w * (0.5f + rx * sin(p * fx + px)), h * (0.5f + ry * cos(p * fy + py)))
                val radius = w * r * breathe
                drawCircle(Brush.radialGradient(listOf(color.copy(alpha = a), Color.Transparent), c, radius), radius, c)
            }
            val a = (0.62f + 0.3f * bst).coerceAtMost(0.95f)
            blob(c0, 1, 2, 0.0f, 0.4f, 0.34f, 0.30f, 0.50f, a)
            blob(c1, 2, 1, 1.7f, 2.2f, 0.36f, 0.32f, 0.46f, a * 0.9f)
            blob(c2, 1, 3, 3.1f, 0.9f, 0.30f, 0.28f, 0.40f, a * 0.7f)
            blob(c3, 3, 1, 4.4f, 5.0f, 0.34f, 0.30f, 0.46f, a * 0.8f)
        },
    )
}

/** Достаёт читаемые акценты из палитры обложки: чуть светлее, чем «фоновый» тон ауры. */
fun CoverPalette.toAccent(): CoverAccent = CoverAccent(vibrant.aura(0.58f, 0.85f), dominant.aura(0.55f, 0.8f))
