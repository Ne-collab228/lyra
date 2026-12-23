package com.volna.music.ui.screens.wave

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.volna.music.R
import com.volna.music.domain.Bands
import com.volna.music.ui.components.CoverAccent
import com.volna.music.ui.components.LocalWaveFrozenTime
import com.volna.music.ui.components.rememberAppStarted
import com.volna.music.ui.theme.LocalMotionEnabled
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private const val TWO_PI = (2.0 * PI).toFloat()
private const val RAYS = 28
private val StillBands = Bands(bass = 0.25f, mid = 0.3f, treble = 0.25f)

/**
 * Фаза «дыхания» фона (рад). Кадры запрашиваются ТОЛЬКО когда играет музыка, приложение на экране и анимации
 * не отключены: на паузе, в фоне и при «Удалить анимации» цикл не крутится вовсе. Значение читать в draw-блоке.
 */
@Composable
fun rememberWavePhase(playing: Boolean): State<Float> {
    val frozen = LocalWaveFrozenTime.current
    val motion = LocalMotionEnabled.current
    val started = rememberAppStarted()
    val desktop = com.volna.music.ui.LocalDesktopUi.current
    val still = desktop && com.volna.music.ui.components.DesktopMotion.still
    val phase = remember { mutableFloatStateOf(frozen ?: 0.8f) }
    if (frozen != null) {
        phase.floatValue = frozen
        return phase
    }
    LaunchedEffect(playing, motion, started, desktop, still) {
        if (!playing || !motion || !started || still) return@LaunchedEffect
        var last = 0L
        while (true) {
            androidx.compose.runtime.withFrameNanos { now ->
                if (last != 0L) phase.floatValue = (phase.floatValue + (now - last) / 1e9f * 0.7f) % TWO_PI
                last = now
            }
            // desktop: фон не просит каждый кадр экрана, ему хватает частоты декоративных анимаций (см. DesktopMotion)
            if (desktop) kotlinx.coroutines.delay(com.volna.music.ui.components.decorativeDelayMs(System.nanoTime(), com.volna.music.ui.components.DesktopMotion.fps))
        }
    }
    return phase
}

/**
 * Сглаживание уровней: быстрая атака, медленный спад (делается в draw, без рекомпозиций).
 * Коэффициенты заданы «на кадр 60 Гц» и пересчитываются по реально прошедшему времени, поэтому спад одинаков
 * на 60/90/120 Гц дисплеях.
 */
internal class BandSmoother {
    private var b = Float.NaN
    private var m = 0f
    private var t = 0f

    /** [dtMs] — время с прошлого вызова (мс). dt = 0 (повторная отрисовка того же кадра) уровни не меняет. */
    fun update(raw: Bands, dtMs: Float): Bands {
        if (b.isNaN()) { b = raw.bass; m = raw.mid; t = raw.treble }
        else {
            val frames = (dtMs.coerceIn(0f, MAX_DT_MS)) / REF_FRAME_MS
            b += (raw.bass - b) * gain(if (raw.bass > b) 0.55f else 0.10f, frames)
            m += (raw.mid - m) * gain(if (raw.mid > m) 0.35f else 0.08f, frames)
            t += (raw.treble - t) * gain(if (raw.treble > t) 0.6f else 0.18f, frames)
        }
        return Bands(b, m, t)
    }

    companion object {
        const val REF_FRAME_MS = 1000f / 60f
        const val MAX_DT_MS = 100f
        /** Доля пути к цели за [frames] опорных кадров: 1 − (1 − k)^frames. */
        fun gain(perFrame: Float, frames: Float): Float = 1f - Math.pow((1f - perFrame).toDouble(), frames.toDouble()).toFloat()
    }
}

/** Заранее собранные кисти фона: цвета обложки меняются редко, а позиция/радиус — каждый кадр (их даёт трансформация). */
private class WaveBrushes(accent: CoverAccent) {
    private fun unit(c: Color) = Brush.radialGradient(listOf(c, Color.Transparent), Offset.Zero, 1f)
    val b1 = unit(accent.primary)
    val b2 = unit(accent.secondary)
    val b3 = unit(lerp(accent.primary, accent.secondary, 0.5f))
    val b4 = unit(lerp(accent.secondary, Color.White, 0.25f))
    val glow = unit(Color.White)
}

/** true — масштабировать звезду по меньшей стороне и держать целиком в окне (desktop); на телефоне false. */
val LocalWaveLogoFit = androidx.compose.runtime.staticCompositionLocalOf { false }

/** Подмена уровней звука (для проверочных кадров desktop, например пик баса). На телефоне всегда null. */
val LocalWaveLevelsOverride = androidx.compose.runtime.staticCompositionLocalOf<Bands?> { null }

/**
 * Живой логотип Lyra на фоне экрана «Волна»: цветные пятна (цвета обложки), звезда и лучи.
 * Бас — раздувает звезду и пятна, верха — мерцание лучей, тишина/пауза — спокойное мягкое свечение.
 * Всё рисуется одним drawBehind, уровни и фаза читаются только в draw (без рекомпозиции на кадр).
 */
@Composable
fun WaveLogoBackground(
    accent: CoverAccent,
    playing: Boolean,
    phase: State<Float>,
    levels: () -> Bands,
    modifier: Modifier = Modifier,
    /** Всплеск лайка (0..1) — раздувает звезду. */
    boost: () -> Float = { 0f },
    /** Насколько спрятать звезду (1 — полностью): на её месте показывается палец вверх/вниз. */
    starHide: () -> Float = { 0f },
    /** Центр логотипа по вертикали, доля высоты. */
    centerY: () -> Float = { 0.4f },
) {
    val fit = LocalWaveLogoFit.current
    // desktop, «меньше нагрузки»: неподвижный кадр со средними уровнями
    val still = fit && com.volna.music.ui.components.DesktopMotion.still
    val forced = LocalWaveLevelsOverride.current
    val energy by animateFloatAsState(if (playing) 1f else 0f, tween(1200), label = "waveBgEnergy")
    val painter = painterResource(R.drawable.ic_launcher_monochrome)
    val smoother = remember { BandSmoother() }
    val brushes = remember(accent.primary, accent.secondary) { WaveBrushes(accent) }
    val lastNs = remember { longArrayOf(0L) }
    Box(
        modifier.drawBehind {
            val w = size.width
            val h = size.height
            val p = phase.value
            val e = energy
            val nowNs = System.nanoTime()
            val dtMs = if (lastNs[0] == 0L) 0f else (nowNs - lastNs[0]) / 1e6f
            lastNs[0] = nowNs
            // desktop: уровни читаются без подписки, перерисовку задаёт только фаза (иначе кадров было бы вдвое больше)
            val s = if (still) StillBands else smoother.update(
                if (e > 0.01f) forced ?: (if (fit) Snapshot.withoutReadObservation { levels() } else levels()) else Bands.Silent, dtMs,
            )
            val bass = s.bass * e
            val treble = s.treble * e
            val mid = s.mid * e
            val bst = boost()
            val cy = centerY()
            val c = Offset(w * 0.5f, h * cy)
            // desktop: единица размера звезды — от меньшей стороны, но так, чтобы звезда целиком (с пиком баса) и лучи
            // оставались в окне; на телефоне — ширина, как раньше
            val lim = minOf(cy, 1f - cy) * h
            val u = if (fit) minOf(minOf(w, h), 1.8f * lim) else w
            val swell = 1f + 0.20f * bass + 0.18f * bst + 0.03f * sin(p * 3f)

            // кисть единичного радиуса в начале координат; позицию и размер задаёт трансформация — без аллокаций на кадр
            fun blob(brush: Brush, fx: Int, fy: Int, px: Float, py: Float, rx: Float, ry: Float, r: Float, a: Float) {
                val ox = w * (0.5f + rx * sin(p * fx + px))
                val oy = h * (cy + ry * cos(p * fy + py))
                val rad = w * r * swell
                withTransform({ translate(ox, oy); scale(rad, rad, Offset.Zero) }) {
                    drawCircle(brush, 1f, Offset.Zero, alpha = a.coerceIn(0f, 1f))
                }
            }
            val a = 0.52f + 0.10f * mid + 0.10f * e
            blob(brushes.b1, 1, 2, 0f, 0.4f, 0.30f, 0.14f, 0.62f, a)
            blob(brushes.b2, 2, 1, 1.7f, 2.2f, 0.32f, 0.16f, 0.58f, a * 0.9f)
            blob(brushes.b3, 1, 3, 3.1f, 0.9f, 0.26f, 0.12f, 0.50f, a * 0.7f)
            blob(brushes.b4, 3, 1, 4.4f, 5.0f, 0.30f, 0.14f, 0.46f, a * 0.55f)

            // мягкий белый ореол под звездой
            val glowR = u * 0.62f * swell
            withTransform({ translate(c.x, c.y); scale(glowR, glowR, Offset.Zero) }) {
                drawCircle(brushes.glow, 1f, Offset.Zero, alpha = (0.20f + 0.16f * bass).coerceIn(0f, 1f))
            }
            // лучи: мерцают от верхних частот; у каждого свой сдвиг фазы
            val inner = if (fit) 0.44f * u * (1f + 0.10f * bass + 0.08f * bst) * 1.06f else u * 0.40f * (1f + 0.08f * bass)
            val stroke = 2.5f.dp.toPx()
            val shimmerMul = (0.20f + 0.80f * treble)
            for (i in 0 until RAYS) {
                val ang = TWO_PI * i / RAYS + p * 0.05f
                val sh = 0.5f + 0.5f * sin(p * 6f + i * 2.399f)
                val len0 = u * (0.07f + 0.17f * shimmerMul * sh) * (if (i % 2 == 0) 1f else 0.6f)
                val len = if (fit) minOf(len0, (0.97f * lim - inner).coerceAtLeast(0f)) else len0
                val alpha = ((0.16f + 0.60f * treble * sh) * (0.5f + 0.5f * e)) * (1f - 0.6f * starHide())
                val dx = cos(ang)
                val dy = sin(ang)
                drawLine(
                    Color.White.copy(alpha = alpha.coerceIn(0f, 1f)),
                    Offset(c.x + dx * inner, c.y + dy * inner), Offset(c.x + dx * (inner + len), c.y + dy * (inner + len)),
                    strokeWidth = stroke, cap = StrokeCap.Round,
                )
            }
            // звезда Lyra
            val sz = u * 1.6f * (1f + 0.10f * bass + 0.08f * bst)
            val starA = (0.30f + 0.08f * e + 0.18f * bass) * (1f - starHide())
            if (starA > 0.01f) {
                translate(c.x - sz / 2f, c.y - sz / 2f) {
                    with(painter) { draw(Size(sz, sz), alpha = starA.coerceIn(0f, 1f), colorFilter = ColorFilter.tint(Color.White)) }
                }
            }
            // затемнение: фон не должен перетягивать внимание с обложки
            drawRect(Color.Black.copy(alpha = 0.20f))
        },
    )
}
