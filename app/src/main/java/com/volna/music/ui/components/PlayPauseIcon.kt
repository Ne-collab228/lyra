package com.volna.music.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.volna.music.ui.theme.Motion

// Каждая половина — четырёхугольник. «Играть»: треугольник, разрезанный вертикально пополам. «Пауза»: две планки.
private val PlayLeft = floatArrayOf(0.30f, 0.20f, 0.52f, 0.33f, 0.52f, 0.67f, 0.30f, 0.80f)
private val PlayRight = floatArrayOf(0.52f, 0.33f, 0.78f, 0.50f, 0.78f, 0.50f, 0.52f, 0.67f)
private val PauseLeft = floatArrayOf(0.27f, 0.20f, 0.43f, 0.20f, 0.43f, 0.80f, 0.27f, 0.80f)
private val PauseRight = floatArrayOf(0.57f, 0.20f, 0.73f, 0.20f, 0.73f, 0.80f, 0.57f, 0.80f)

/** Иконка play ↔ pause с плавным морфингом форм (одна Canvas, прогресс читается в draw-блоке). */
@Composable
fun PlayPauseIcon(playing: Boolean, tint: Color, modifier: Modifier = Modifier, size: Dp = 32.dp) {
    val p by animateFloatAsState(if (playing) 1f else 0f, tween(Motion.Short, easing = Motion.Emphasized), label = "playPause")
    Canvas(modifier.size(size)) {
        val s = this.size.minDimension
        val t = p
        fun quad(a: FloatArray, b: FloatArray): Path = Path().apply {
            for (i in 0 until 4) {
                val x = (a[i * 2] + (b[i * 2] - a[i * 2]) * t) * s
                val y = (a[i * 2 + 1] + (b[i * 2 + 1] - a[i * 2 + 1]) * t) * s
                if (i == 0) moveTo(x, y) else lineTo(x, y)
            }
            close()
        }
        val left = quad(PlayLeft, PauseLeft)
        val right = quad(PlayRight, PauseRight)
        val r = s * 0.05f
        // заливка + обводка той же краской со скруглёнными стыками — мягкие углы без отдельных путей
        drawPath(left, tint, style = Fill)
        drawPath(right, tint, style = Fill)
        drawPath(left, tint, style = Stroke(r * 2f, join = StrokeJoin.Round))
        drawPath(right, tint, style = Stroke(r * 2f, join = StrokeJoin.Round))
    }
}
