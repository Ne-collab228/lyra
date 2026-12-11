package com.volna.music.ui.components

import android.graphics.RuntimeShader
import android.os.Build
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.Box
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner as ComposeLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.PI
import kotlin.math.sin

/** Режим отрисовки фона волны. */
enum class WaveRenderMode { Shader, Canvas, Static }

val LocalWaveRenderMode = compositionLocalOf<WaveRenderMode?> { null }
/** Фиксированное время для тестов (null — живая анимация). */
val LocalWaveFrozenTime = compositionLocalOf<Float?> { null }

@Composable
fun defaultWaveMode(): WaveRenderMode {
    LocalWaveRenderMode.current?.let { return it }
    val context = LocalContext.current
    return remember {
        val scale = runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
        when {
            scale == 0f -> WaveRenderMode.Static
            Build.VERSION.SDK_INT >= 33 -> WaveRenderMode.Shader
            else -> WaveRenderMode.Canvas
        }
    }
}

/**
 * Анимированный фон «Приливы»: перетекающие синусоидальные ленты.
 * [level] 0..1 — энергия трека, [pulse] 0..1 — импульс (лайк).
 */
@Composable
fun WaveBackground(
    modifier: Modifier = Modifier,
    c1: Color, c2: Color, c3: Color,
    level: Float = 0.3f,
    pulse: Float = 0f,
    animate: Boolean = true,
    base: Color = Color(0xFF0A0C12),
) {
    var mode = defaultWaveMode()
    val shaderOk = remember { Build.VERSION.SDK_INT >= 33 && runCatching { AgslWave.create() }.isSuccess }
    if (mode == WaveRenderMode.Shader && !shaderOk) mode = WaveRenderMode.Canvas
    val frozen = LocalWaveFrozenTime.current
    val time = remember { mutableFloatStateOf(frozen ?: 0f) }
    val lifecycle = ComposeLifecycleOwner.current.lifecycle
    if (frozen == null && animate && mode != WaveRenderMode.Static) {
        LaunchedEffect(lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                var last = 0L
                while (true) {
                    withFrameNanos { now ->
                        if (now - last >= 33_000_000L) { // 30 кадров/с
                            last = now
                            time.floatValue = (now / 1_000_000_000.0).toFloat() % 3600f
                        }
                    }
                }
            }
        }
    }
    val levelState = rememberUpdatedState(level)
    val pulseState = rememberUpdatedState(pulse)
    val colors = rememberUpdatedState(Triple(c1, c2, c3))
    val drawMode = mode

    Box(
        modifier.drawWithCache {
            val size = this.size
            if (drawMode == WaveRenderMode.Shader && Build.VERSION.SDK_INT >= 33) {
                val shader = AgslWave.create()
                val brush = ShaderBrush(shader)
                onDrawBehind {
                    val (a, b, c) = colors.value
                    AgslWave.update(shader, size, time.floatValue, levelState.value, pulseState.value, a, b, c, base)
                    drawRect(brush)
                }
            } else {
                onDrawBehind {
                    drawRect(base)
                    drawCanvasWaves(
                        size, time.floatValue, levelState.value, pulseState.value,
                        colors.value.toList(), drawMode == WaveRenderMode.Static,
                    )
                }
            }
        },
    )
}

/** Упрощённая версия на Canvas: три слоя синусоид с вертикальными градиентами. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawCanvasWaves(
    size: Size, time: Float, level: Float, pulse: Float, colors: List<Color>, static: Boolean,
) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    val t = if (static) 0f else time
    val amp = h * (0.045f + 0.06f * level + 0.05f * pulse)
    val layers = listOf(
        Triple(0.62f, 1.0f, 0.70f), // baseY, частота, фаза скорости
        Triple(0.76f, 1.45f, -0.55f),
        Triple(0.50f, 0.7f, 0.35f),
    )
    // от дальнего слоя к ближнему
    for (i in layers.indices.reversed()) {
        val (baseY, freq, speed) = layers[i]
        val color = colors[i % colors.size]
        val path = Path()
        val step = (w / 48f).coerceAtLeast(4f)
        var x = 0f
        val twoPi = (2.0 * PI).toFloat()
        path.moveTo(0f, h)
        while (x <= w + step) {
            val u = x / w
            val y = h * baseY +
                amp * sin(u * twoPi * 1.2f * freq + t * speed + i) +
                amp * 0.5f * sin(u * twoPi * 2.3f * freq - t * speed * 0.7f + i * 1.7f)
            if (x == 0f) path.lineTo(0f, y) else path.lineTo(x, y)
            x += step
        }
        path.lineTo(w, h)
        path.close()
        val top = h * (baseY - 0.14f)
        drawPath(
            path,
            Brush.verticalGradient(
                colors = listOf(color.copy(alpha = 0.78f - i * 0.1f), color.copy(alpha = 0.18f), Color.Transparent),
                startY = top, endY = h * 1.02f,
            ),
        )
    }
    // Мягкое свечение сверху (блики)
    drawRect(
        Brush.verticalGradient(
            listOf(colors[0].copy(alpha = 0.10f + 0.1f * pulse), Color.Transparent),
            startY = 0f, endY = h * 0.5f,
        ),
    )
}

/** AGSL-реализация (API 33+). Отдельный объект, чтобы класс RuntimeShader не грузился на старых API. */
@RequiresApi(33)
internal object AgslWave {
    private const val SRC = """
uniform float2 resolution;
uniform float time;
uniform float level;
uniform float pulse;
uniform float3 c1;
uniform float3 c2;
uniform float3 c3;
uniform float3 base;

float ribbon(float y, float center, float width) {
    float d = abs(y - center) / width;
    return exp(-d * d * 2.2);
}

half4 main(float2 fc) {
    float2 uv = fc / resolution;
    float amp = 0.035 + 0.055 * level + 0.05 * pulse;
    float t = time;
    float w1 = sin(uv.x * 6.0 + t * 0.7) * amp + sin(uv.x * 11.0 - t * 0.9) * amp * 0.35;
    float w2 = sin(uv.x * 8.5 - t * 0.5 + 1.7) * amp * 0.8 + sin(uv.x * 4.0 + t * 0.4) * amp * 0.5;
    float w3 = sin(uv.x * 4.5 + t * 0.3 + 3.1) * amp * 1.2;
    float b1 = ribbon(uv.y, 0.66 + w1, 0.20);
    float b2 = ribbon(uv.y, 0.52 + w2, 0.17);
    float b3 = ribbon(uv.y, 0.78 + w3, 0.22);
    float3 col = base;
    col = mix(col, c3, clamp(b3 * 0.85, 0.0, 1.0));
    col = mix(col, c2, clamp(b2 * 0.80, 0.0, 1.0));
    col = mix(col, c1, clamp(b1 * 0.92, 0.0, 1.0));
    // блики (caustics)
    float caustic = pow(max(0.0, sin(uv.x * 18.0 + t * 1.3 + sin(uv.y * 9.0 + t) * 2.0)), 8.0);
    col += caustic * 0.07 * (b1 + b2);
    col += pulse * 0.10;
    // верхнее виньетирование
    col = mix(col, base, smoothstep(0.55, 0.0, uv.y) * 0.55);
    // зерно
    float n = fract(sin(dot(fc, float2(12.9898, 78.233))) * 43758.5453);
    col += (n - 0.5) * 0.025;
    return half4(col, 1.0);
}
"""

    fun create(): RuntimeShader = RuntimeShader(SRC)

    fun update(
        s: RuntimeShader, size: Size, time: Float, level: Float, pulse: Float,
        a: Color, b: Color, c: Color, base: Color,
    ) {
        s.setFloatUniform("resolution", size.width, size.height)
        s.setFloatUniform("time", time)
        s.setFloatUniform("level", level)
        s.setFloatUniform("pulse", pulse)
        s.setFloatUniform("c1", a.red, a.green, a.blue)
        s.setFloatUniform("c2", b.red, b.green, b.blue)
        s.setFloatUniform("c3", c.red, c.green, c.blue)
        s.setFloatUniform("base", base.red, base.green, base.blue)
    }
}
