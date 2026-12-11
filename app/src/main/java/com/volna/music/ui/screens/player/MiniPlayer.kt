package com.volna.music.ui.screens.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import com.volna.music.ui.components.Cover
import com.volna.music.ui.components.LikeButton
import com.volna.music.ui.components.rememberCoverPalette
import com.volna.music.ui.components.toBackgroundTone
import com.volna.music.ui.theme.volna
import com.volna.music.domain.model.LikeStatus
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** Мини-плеер: тап/свайп вверх — раскрыть, свайп влево/вправо — следующий/предыдущий трек. */
@Composable
fun MiniPlayer(
    ui: PlayerUi,
    onExpand: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onLike: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val track = ui.track ?: return
    val palette = rememberCoverPalette(track.thumbnailUrl, track.title)
    val bg = palette.dominant.toBackgroundTone(0.2f, 0.55f)
    val scope = rememberCoroutineScope()
    val offsetX = remember { Animatable(0f) }
    val density = LocalDensity.current
    val widthState = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }

    Surface(
        modifier
            .fillMaxWidth()
            .height(64.dp)
            .padding(horizontal = 8.dp)
            .onSizeChanged { widthState.floatValue = it.width.toFloat() }
            .offset { IntOffset(offsetX.value.roundToInt(), 0) }
            .graphicsLayer { alpha = 1f - (abs(offsetX.value) / (widthState.floatValue.coerceAtLeast(1f))).coerceIn(0f, 0.6f) }
            .draggable(
                orientation = Orientation.Horizontal,
                state = rememberDraggableState { d -> scope.launch { offsetX.snapTo(offsetX.value + d) } },
                onDragStopped = { velocity ->
                    val widthPx = widthState.floatValue
                    val threshold = widthPx * 0.3f
                    val vThreshold = with(density) { 800.dp.toPx() }
                    scope.launch {
                        when {
                            offsetX.value < -threshold || velocity < -vThreshold -> {
                                offsetX.animateTo(-widthPx, tween(120)); onNext(); offsetX.snapTo(widthPx * 0.5f); offsetX.animateTo(0f, tween(180))
                            }
                            offsetX.value > threshold || velocity > vThreshold -> {
                                offsetX.animateTo(widthPx, tween(120)); onPrevious(); offsetX.snapTo(-widthPx * 0.5f); offsetX.animateTo(0f, tween(180))
                            }
                            else -> offsetX.animateTo(0f, tween(160))
                        }
                    }
                },
            )
            .draggable(
                orientation = Orientation.Vertical,
                state = rememberDraggableState { },
                onDragStopped = { v -> if (v < -600f) onExpand() },
            )
            .clickable(onClick = onExpand)
            .semantics { contentDescription = "Мини-плеер: ${track.title}, ${track.artistsText}. Нажмите, чтобы открыть плеер" },
        shape = RoundedCornerShape(20.dp),
        color = bg.copy(alpha = 0.96f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        shadowElevation = 0.dp,
    ) {
        Box(Modifier.fillMaxWidth().fillMaxHeight()) {
            Row(
                Modifier.fillMaxWidth().fillMaxHeight().padding(start = 8.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Cover(track.thumbnailUrl, track.title, Modifier.size(48.dp), RoundedCornerShape(12.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        track.title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.volna.onMedia,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        if (ui.isWave) "Моя волна · ${track.artistsText}" else track.artistsText,
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.volna.onMediaVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                if (ui.isWave) {
                    LikeButton(
                        liked = ui.like == LikeStatus.LIKE, onClick = onLike, size = 44.dp, iconSize = 24.dp,
                        idleTint = MaterialTheme.volna.onMedia,
                    )
                }
                IconButton(onClick = onPlayPause, modifier = Modifier.size(48.dp)) {
                    if (ui.isBuffering && !ui.isPlaying) {
                        CircularProgressIndicator(Modifier.size(24.dp), color = MaterialTheme.volna.onMedia, strokeWidth = 2.dp)
                    } else {
                        Icon(
                            if (ui.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            if (ui.isPlaying) "Пауза" else "Играть",
                            Modifier.size(32.dp), tint = MaterialTheme.volna.onMedia,
                        )
                    }
                }
            }
            // линия прогресса 2 dp внизу
            Box(
                Modifier.align(Alignment.BottomStart).fillMaxWidth().height(2.dp).drawBehind {
                    drawRect(Color.White.copy(alpha = 0.12f))
                    drawRect(Color(0xFF2EE6C5), size = Size(size.width * ui.progress, size.height))
                },
            )
        }
    }
}

