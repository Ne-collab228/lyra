package com.volna.music.ui.season

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.volna.music.ui.components.DesktopMotion
import com.volna.music.ui.components.LocalWaveFrozenTime
import com.volna.music.ui.components.rememberAppStarted
import com.volna.music.ui.components.rememberThrottledClock
import com.volna.music.ui.theme.LocalMotionEnabled
import com.volna.music.ui.theme.LocalVolnaColors
import kotlin.math.PI
import kotlin.math.sin

/** Идёт ли снег: анимации включены, приложение на экране, нет «меньшей нагрузки», экономии заряда и клипа. */
fun snowRuns(motion: Boolean, visible: Boolean, lowPower: Boolean, powerSave: Boolean, clip: Boolean = false): Boolean =
    motion && visible && !lowPower && !powerSave && !clip

private class Flake(val x: Float, val y: Float, val depth: Float, val phase: Float)

private const val MAX_FLAKES = 70

private val Flakes: List<Flake> = java.util.Random(31L).let { r ->
    List(MAX_FLAKES) { Flake(r.nextFloat(), r.nextFloat(), r.nextFloat(), r.nextFloat() * (2 * PI).toFloat()) }
}

private val LightSnow = Color(0xFF7598C2)

/**
 * Снег на фоне: отдельный слой под содержимым, нажатия не ловит, перерисовывается только он. Не чаще 30 кадров в
 * секунду (часы декоративных анимаций). Когда идти не должен, слоя нет вовсе. Без новогоднего оформления — пусто.
 */
@Composable
fun SeasonSnow(modifier: Modifier = Modifier.fillMaxSize(), clip: Boolean = false) {
    if (!LocalVolnaColors.current.festive) return
    val visible = rememberAppStarted()
    val motion = LocalMotionEnabled.current
    val still = DesktopMotion.still
    // экономию заряда и видимость окна спрашиваем, только когда снегу вообще есть смысл идти
    if (!snowRuns(motion, visible, still, powerSave = false, clip)) return
    if (rememberPowerSave()) return
    val frozen = LocalWaveFrozenTime.current
    val time: State<Float> = if (frozen != null) remember(frozen) { mutableFloatStateOf(frozen) } else rememberThrottledClock(true)
    val dark = LocalVolnaColors.current.isDark
    Box(modifier.clipToBounds().graphicsLayer().drawBehind { drawSnow(time.value, dark) })
}

private fun DrawScope.drawSnow(t: Float, dark: Boolean) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    val unit = 1.dp.toPx()
    val count = (w / unit * (h / unit) / 9_000f).toInt().coerceIn(minOf(24, MAX_FLAKES), MAX_FLAKES)
    val color = if (dark) Color.White else LightSnow
    val margin = 8f * unit
    val span = h + 2 * margin
    for (i in 0 until count) {
        val f = Flakes[i]
        val d = f.depth
        val r = (1.0f + 1.8f * d) * unit
        val y = (f.y * span + t * (12f + 22f * d) * unit) % span - margin
        val x = f.x * w + sin(t * (0.35f + 0.4f * d) + f.phase) * (6f + 10f * d) * unit
        val a = if (dark) 0.16f + 0.40f * d else 0.22f + 0.33f * d
        val c = Offset(x, y)
        drawCircle(color.copy(alpha = a * 0.12f), r * 1.8f, c)
        drawCircle(color.copy(alpha = a * 0.3f), r * 1.25f, c)
        drawCircle(color.copy(alpha = a * 0.8f), r * 0.85f, c)
    }
}

/**
 * Тонкая гирлянда над шапкой экрана: провод с провисами и тёплые лампочки. Неподвижная, стоит в раскладке (ничего
 * не закрывает) и прокручивается вместе с шапкой. Без новогоднего оформления не занимает места.
 */
@Composable
fun SeasonGarland(modifier: Modifier = Modifier) {
    if (!LocalVolnaColors.current.festive) return
    val dark = LocalVolnaColors.current.isDark
    Canvas(modifier.fillMaxWidth().height(20.dp).clipToBounds()) { drawGarland(dark) }
}

private val Bulbs = listOf(Festive.Gold, Festive.Red, Festive.Warm, Festive.Pine)

private fun DrawScope.drawGarland(dark: Boolean) {
    val unit = 1.dp.toPx()
    val spans = (size.width / (76f * unit)).toInt().coerceAtLeast(1)
    val w = size.width / spans
    val top = 1.5f * unit
    val sag = 12f * unit
    val wire = if (dark) Color(0xFF2F6B4B) else Color(0xFF2E7A52)
    val path = Path()
    path.moveTo(0f, top)
    for (i in 0 until spans) path.quadraticTo(w * (i + 0.5f), top + sag, w * (i + 1), top)
    drawPath(path, wire, style = Stroke(1.4f * unit, cap = StrokeCap.Round))
    var n = 0
    for (i in 0 until spans) for (k in 1..3) {
        val s = k / 4f
        val x = w * (i + s)
        val y = top + 2f * s * (1f - s) * sag
        val color = Bulbs[n++ % Bulbs.size]
        // в светлой теме «тёплый белый» на белом не виден
        val bulb = if (!dark && color == Festive.Warm) Color(0xFFE9A93A) else color
        drawCircle(bulb.copy(alpha = if (dark) 0.16f else 0.12f), 7f * unit, Offset(x, y + 6f * unit))
        drawRect(wire, Offset(x - 1.5f * unit, y - 0.5f * unit), Size(3f * unit, 3f * unit))
        drawOval(bulb, Offset(x - 2.6f * unit, y + 2f * unit), Size(5.2f * unit, 7.5f * unit))
        drawCircle(Color.White.copy(alpha = 0.65f), 0.9f * unit, Offset(x - 0.9f * unit, y + 4.2f * unit))
    }
}

/** Маленький колпак у логотипа. Положение задаёт [modifier]; без новогоднего оформления не рисуется. */
@Composable
fun SeasonHat(modifier: Modifier = Modifier) {
    if (!LocalVolnaColors.current.festive) return
    Canvas(modifier.size(22.dp)) {
        val s = size.minDimension
        val cap = Path().apply {
            moveTo(s * 0.12f, s * 0.74f)
            cubicTo(s * 0.20f, s * 0.20f, s * 0.55f, s * 0.02f, s * 0.86f, s * 0.30f)
            lineTo(s * 0.90f, s * 0.50f)
            cubicTo(s * 0.74f, s * 0.36f, s * 0.68f, s * 0.40f, s * 0.70f, s * 0.74f)
            close()
        }
        drawPath(cap, Festive.Red)
        drawLine(Color.White, Offset(s * 0.12f, s * 0.77f), Offset(s * 0.72f, s * 0.77f), s * 0.20f, StrokeCap.Round)
        drawCircle(Color.White, s * 0.13f, Offset(s * 0.87f, s * 0.55f))
    }
}
