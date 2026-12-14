package com.volna.music.ui.screens.home

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.volna.music.ui.components.LocalWaveFrozenTime
import com.volna.music.ui.components.WaveRenderMode
import com.volna.music.ui.components.defaultWaveMode
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val Teal = Color(0xFF2EE6C5)
private val Sky = Color(0xFF4FB2F5)
private val Violet = Color(0xFF8B7CFF)
private val Pink = Color(0xFFFF5FA2)
private val Orange = Color(0xFFFF9F43)

/**
 * Яркий живой градиент блока «Моя волна»: бирюза → голубой → фиолетовый, по которому медленно плывут
 * розовые и оранжевые всполохи. API 33+ — AGSL-шейдер, иначе — анимированные радиальные градиенты на Canvas.
 * Фаза зациклена (период ≈ 26 с), поэтому переливание бесшовное.
 */
@Composable
fun WaveHeroBackground(playing: Boolean, modifier: Modifier = Modifier, livePhase: State<Float>? = null) {
    val phase = livePhase ?: rememberHeroPhase(playing)
    var mode = defaultWaveMode()
    val shaderOk = remember { Build.VERSION.SDK_INT >= 33 && runCatching { HeroShader.create() }.isSuccess }
    if (mode == WaveRenderMode.Shader && !shaderOk) mode = WaveRenderMode.Canvas
    val drawMode = mode
    Box(
        modifier.drawWithCache {
            val size = this.size
            if (drawMode == WaveRenderMode.Shader && Build.VERSION.SDK_INT >= 33) {
                val shader = HeroShader.create()
                val brush = ShaderBrush(shader)
                onDrawBehind {
                    HeroShader.update(shader, size.width, size.height, phase.value)
                    drawRect(brush)
                }
            } else {
                onDrawBehind { drawHeroCanvas(phase.value) }
            }
        },
    )
}

@Composable
private fun rememberHeroPhase(playing: Boolean): State<Float> {
    val frozen = LocalWaveFrozenTime.current
    if (frozen != null) return remember(frozen) { mutableFloatStateOf(frozen) }
    if (!com.volna.music.ui.components.rememberAppStarted()) return remember { mutableFloatStateOf(0f) }
    val t = rememberInfiniteTransition(label = "heroBg")
    return t.animateFloat(
        0f, (2 * PI).toFloat(),
        infiniteRepeatable(tween(if (playing) 18000 else 26000, easing = LinearEasing), RepeatMode.Restart),
        label = "heroBgPhase",
    )
}

/** Фолбэк (API < 33): линейная основа + четыре плывущих радиальных пятна. */
private fun DrawScope.drawHeroCanvas(ph: Float) {
    val w = size.width
    val h = size.height
    drawRect(
        Brush.linearGradient(
            0f to Teal, 0.5f to Sky, 1f to Violet,
            start = Offset(w * (0.0f + 0.12f * sin(ph)), 0f), end = Offset(w * (1f - 0.12f * cos(ph)), h),
        ),
    )
    fun spot(color: Color, cx: Float, cy: Float, r: Float, a: Float) {
        val c = Offset(w * cx, h * cy)
        drawCircle(Brush.radialGradient(listOf(color.copy(alpha = a), Color.Transparent), c, r), r, c)
    }
    spot(Pink, 0.80f + 0.14f * sin(ph), 0.28f + 0.16f * cos(ph), w * 0.62f, 0.90f)
    spot(Orange, 0.18f + 0.14f * cos(ph + 1f), 0.82f + 0.10f * sin(ph + 1f), w * 0.55f, 0.80f)
    spot(Teal, 0.30f + 0.18f * sin(ph + 2.4f), 0.22f + 0.12f * cos(ph * 2f), w * 0.55f, 0.85f)
    spot(Violet, 0.85f + 0.10f * cos(ph + 3.2f), 0.85f + 0.08f * sin(ph + 3f), w * 0.60f, 0.85f)
    spot(Color.White, 0.55f + 0.2f * sin(ph * 2f), 0.45f + 0.15f * cos(ph), w * 0.35f, 0.16f)
}

@RequiresApi(33)
internal object HeroShader {
    private const val SRC = """
uniform float2 resolution;
uniform float phase;

float spot(float2 p, float2 c, float r) {
    float2 d = (p - c) / r;
    return exp(-dot(d, d) * 2.0);
}

half4 main(float2 fc) {
    float2 uv = fc / resolution;
    float asp = resolution.x / resolution.y;
    float2 p = float2(uv.x * asp, uv.y);
    float t = phase;
    // доменное искажение: поле «перетекает»
    float2 q = p;
    q += 0.16 * float2(sin(p.y * 3.1 + t), cos(p.x * 3.3 - t));
    q += 0.09 * float2(sin(q.y * 6.0 - 2.0 * t), cos(q.x * 5.2 + 2.0 * t));
    float g = 0.5 + 0.5 * sin(q.x * 1.9 + q.y * 1.5 + t);
    g = clamp(g * 0.85 + uv.y * 0.22 - uv.x * 0.05, 0.0, 1.0);
    float3 teal = float3(0.180, 0.902, 0.773);
    float3 sky = float3(0.310, 0.698, 0.961);
    float3 violet = float3(0.545, 0.486, 1.0);
    float3 pink = float3(1.0, 0.373, 0.635);
    float3 orange = float3(1.0, 0.624, 0.263);
    float3 col = mix(teal, sky, smoothstep(0.05, 0.55, g));
    col = mix(col, violet, smoothstep(0.50, 1.0, g));
    // всполохи
    float s1 = spot(q, float2(asp * (0.78 + 0.16 * sin(t)), 0.30 + 0.18 * cos(t)), 0.46);
    float s2 = spot(q, float2(asp * (0.20 + 0.14 * cos(t + 1.0)), 0.82 + 0.12 * sin(t + 1.0)), 0.42);
    float s3 = spot(q, float2(asp * (0.45 + 0.30 * sin(2.0 * t + 0.5)), 0.55 + 0.20 * cos(t + 2.0)), 0.30);
    col = mix(col, pink, clamp(s1 * 0.85, 0.0, 1.0));
    col = mix(col, orange, clamp(s2 * 0.80, 0.0, 1.0));
    col = mix(col, teal, clamp(s3 * 0.45, 0.0, 1.0));
    // блики
    float c = pow(max(0.0, sin(q.x * 14.0 + t * 2.0 + sin(q.y * 7.0 + t) * 2.0)), 10.0);
    col += c * 0.10;
    return half4(col, 1.0);
}
"""

    fun create(): RuntimeShader = RuntimeShader(SRC)

    fun update(s: RuntimeShader, w: Float, h: Float, phase: Float) {
        s.setFloatUniform("resolution", w, h)
        s.setFloatUniform("phase", phase)
    }
}
