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

/**
 * Фаза «дыхания» фона (рад). Кадры запрашиваются ТОЛЬКО когда играет музыка, приложение на экране и анимации
 * не отключены: на паузе, в фоне и при «Удалить анимации» цикл не крутится вовсе. Значение читать в draw-блоке.
 */
@Composable
fun rememberWavePhase(playing: Boolean): State<Float> {
    val frozen = LocalWaveFrozenTime.current
    val motion = LocalMotionEnabled.current
    val started = rememberAppStarted()
    val phase = remember { mutableFloatStateOf(frozen ?: 0.8f) }
    if (frozen != null) {
        phase.floatValue = frozen
        return phase
    }
    LaunchedEffect(playing, motion, started) {
        if (!playing || !motion || !started) return@LaunchedEffect
        var last = 0L
        while (true) {
            androidx.compose.runtime.withFrameNanos { now ->
                if (last != 0L) phase.floatValue = (phase.floatValue + (now - last) / 1e9f * 0.7f) % TWO_PI
                last = now
            }
        }
    }
    return phase
}

/** Сглаживание уровней: быстрая атака, медленный спад (делается в draw, без рекомпозиций). */
private class BandSmoother {
    private var b = Float.NaN
    private var m = 0f
    private var t = 0f
    fun update(raw: Bands): Bands {
        if (b.isNaN()) { b = raw.bass; m = raw.mid; t = raw.treble }
        else {
            b += (raw.bass - b) * (if (raw.bass > b) 0.55f else 0.10f)
            m += (raw.mid - m) * (if (raw.mid > m) 0.35f else 0.08f)
            t += (raw.treble - t) * (if (raw.treble > t) 0.6f else 0.18f)
        }
        return Bands(b, m, t)
    }
}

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
    centerY: Float = 0.38f,
) {
    val energy by animateFloatAsState(if (playing) 1f else 0f, tween(1200), label = "waveBgEnergy")
    val painter = painterResource(R.drawable.ic_launcher_monochrome)
    val smoother = remember { BandSmoother() }
    Box(
        modifier.drawBehind {
            val w = size.width
            val h = size.height
            val p = phase.value
            val e = energy
            val s = smoother.update(if (e > 0.01f) levels() else Bands.Silent)
            val bass = s.bass * e
            val treble = s.treble * e
            val mid = s.mid * e
            val bst = boost()
            val c = Offset(w * 0.5f, h * centerY)
            val swell = 1f + 0.20f * bass + 0.18f * bst + 0.03f * sin(p * 3f)

            fun blob(color: Color, fx: Int, fy: Int, px: Float, py: Float, rx: Float, ry: Float, r: Float, a: Float) {
                val o = Offset(w * (0.5f + rx * sin(p * fx + px)), h * (centerY + ry * cos(p * fy + py)))
                val rad = w * r * swell
                drawCircle(Brush.radialGradient(listOf(color.copy(alpha = a), Color.Transparent), o, rad), rad, o)
            }
            val a = 0.52f + 0.10f * mid + 0.10f * e
            blob(accent.primary, 1, 2, 0f, 0.4f, 0.30f, 0.14f, 0.62f, a)
            blob(accent.secondary, 2, 1, 1.7f, 2.2f, 0.32f, 0.16f, 0.58f, a * 0.9f)
            blob(lerp(accent.primary, accent.secondary, 0.5f), 1, 3, 3.1f, 0.9f, 0.26f, 0.12f, 0.50f, a * 0.7f)
            blob(lerp(accent.secondary, Color.White, 0.25f), 3, 1, 4.4f, 5.0f, 0.30f, 0.14f, 0.46f, a * 0.55f)

            // мягкий белый ореол под звездой
            val glowR = w * 0.50f * swell
            drawCircle(
                Brush.radialGradient(listOf(Color.White.copy(alpha = 0.16f + 0.14f * bass), Color.Transparent), c, glowR),
                glowR, c,
            )
            // лучи: мерцают от верхних частот; у каждого свой сдвиг фазы
            val inner = w * 0.43f * (1f + 0.08f * bass)
            val stroke = 2.dp.toPx()
            val shimmerMul = (0.20f + 0.80f * treble)
            for (i in 0 until RAYS) {
                val ang = TWO_PI * i / RAYS + p * 0.05f
                val sh = 0.5f + 0.5f * sin(p * 6f + i * 2.399f)
                val len = w * (0.04f + 0.11f * shimmerMul * sh) * (if (i % 2 == 0) 1f else 0.6f)
                val alpha = ((0.07f + 0.55f * treble * sh) * (0.5f + 0.5f * e)) * (1f - 0.6f * starHide())
                val dx = cos(ang)
                val dy = sin(ang)
                drawLine(
                    Color.White.copy(alpha = alpha.coerceIn(0f, 1f)),
                    Offset(c.x + dx * inner, c.y + dy * inner), Offset(c.x + dx * (inner + len), c.y + dy * (inner + len)),
                    strokeWidth = stroke, cap = StrokeCap.Round,
                )
            }
            // звезда Lyra
            val sz = w * 1.12f * (1f + 0.10f * bass + 0.08f * bst)
            val starA = (0.22f + 0.08f * e + 0.14f * bass) * (1f - starHide())
            if (starA > 0.01f) {
                translate(c.x - sz / 2f, c.y - sz / 2f) {
                    with(painter) { draw(Size(sz, sz), alpha = starA.coerceIn(0f, 1f), colorFilter = ColorFilter.tint(Color.White)) }
                }
            }
            // затемнение: фон не должен перетягивать внимание с обложки
            drawRect(Color.Black.copy(alpha = 0.26f))
        },
    )
}
