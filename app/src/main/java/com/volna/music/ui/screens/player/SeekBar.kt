package com.volna.music.ui.screens.player

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.volna.music.ui.components.formatDuration

/** Прогресс с перемоткой: трек 4 dp, бегунок 12 dp (16 при перетаскивании). */
@Composable
fun SeekBar(
    positionMs: Long,
    durationMs: Long,
    bufferedMs: Long,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    activeColor: Color = Color.White,
    trackColor: Color = Color.White.copy(alpha = 0.22f),
) {
    var drag by remember { mutableStateOf<Float?>(null) }
    val duration = durationMs.coerceAtLeast(1L)
    val fraction = drag ?: (positionMs.toFloat() / duration).coerceIn(0f, 1f)
    val buffered = (bufferedMs.toFloat() / duration).coerceIn(0f, 1f)
    val thumb by animateDpAsState(if (drag != null) 8.dp else 6.dp, tween(120), label = "thumb")

    Canvas(
        modifier
            .fillMaxWidth()
            .height(32.dp)
            .semantics {
                stateDescription = "${formatDuration(positionMs)} из ${formatDuration(durationMs)}"
                progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                setProgress { target -> onSeek((target.coerceIn(0f, 1f) * duration).toLong()); true }
            }
            .pointerInput(duration) {
                detectTapGestures { o -> onSeek((o.x / size.width).coerceIn(0f, 1f).times(duration).toLong()) }
            }
            .pointerInput(duration) {
                detectHorizontalDragGestures(
                    onDragStart = { o -> drag = (o.x / size.width).coerceIn(0f, 1f) },
                    onHorizontalDrag = { change, _ -> drag = (change.position.x / size.width).coerceIn(0f, 1f) },
                    onDragEnd = { drag?.let { onSeek((it * duration).toLong()) }; drag = null },
                    onDragCancel = { drag = null },
                )
            },
    ) {
        val h = 4.dp.toPx()
        val y = size.height / 2f
        val r = CornerRadius(h / 2)
        drawRoundRect(trackColor, Offset(0f, y - h / 2), Size(size.width, h), r)
        if (buffered > 0f) drawRoundRect(trackColor.copy(alpha = 0.3f), Offset(0f, y - h / 2), Size(size.width * buffered, h), r)
        val x = size.width * fraction
        drawRoundRect(activeColor, Offset(0f, y - h / 2), Size(x.coerceAtLeast(h), h), r)
        drawCircle(activeColor, thumb.toPx(), Offset(x.coerceIn(thumb.toPx(), size.width - thumb.toPx()), y))
    }
}
