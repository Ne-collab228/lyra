package com.volna.music.ui.screens.player

import com.volna.music.ui.components.ScrollingText
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import com.volna.music.ui.components.PlayPauseIcon
import com.volna.music.ui.components.PlayingBars
import com.volna.music.ui.components.rememberSmoothProgress
import com.volna.music.ui.theme.Motion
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
import com.volna.music.ui.components.aura
import com.volna.music.ui.components.glass
import com.volna.music.ui.theme.Dimens
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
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
    // false, пока поверх раскрыт полный плеер: мини-плеер прозрачен, бегущей строке незачем крутиться
    scrollTitle: Boolean = true,
) {
    val track = ui.track ?: return
    val palette = rememberCoverPalette(track.thumbnailUrl, track.title)
    val tint = if (MaterialTheme.volna.black) androidx.compose.ui.graphics.Color.White else palette.dominant.aura(0.6f, 0.7f)
    val scope = rememberCoroutineScope()
    val offsetX = remember { Animatable(0f) }
    val density = LocalDensity.current
    val widthState = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }

    Box(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .height(Dimens.MiniPlayerHeight)
            .onSizeChanged { widthState.floatValue = it.width.toFloat() }
            .offset { IntOffset(offsetX.value.roundToInt(), 0) }
            .graphicsLayer { alpha = 1f - (abs(offsetX.value) / (widthState.floatValue.coerceAtLeast(1f))).coerceIn(0f, 0.6f) }
            .glass(RoundedCornerShape(30.dp), density = 0.95f, tint = tint, onMedia = true)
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
    ) {
        Row(
            Modifier.fillMaxSize().padding(start = 10.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Cover(track.thumbnailUrl, track.title, Modifier.size(48.dp), RoundedCornerShape(15.dp))
                // «сейчас играет»: затемнение и эквалайзер поверх обложки
                val dim by animateFloatAsState(if (ui.isPlaying) 1f else 0f, tween(Motion.Medium), label = "miniDim")
                Box(
                    Modifier.size(48.dp).graphicsLayer { alpha = dim }.clip(RoundedCornerShape(15.dp)).background(Color.Black.copy(alpha = 0.38f)),
                    contentAlignment = Alignment.Center,
                ) { PlayingBars(ui.isPlaying, color = Color.White) }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                ScrollingText(
                    track.title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold), color = MaterialTheme.volna.onMedia,
                    active = scrollTitle,
                )
                Text(
                    if (ui.isWave) "Моя волна · ${track.artistsText}" else track.artistsText,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.volna.onMediaVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            LikeButton(
                liked = ui.like == LikeStatus.LIKE, onClick = onLike, size = 44.dp, iconSize = 24.dp,
                idleTint = MaterialTheme.volna.onMedia,
            )
            IconButton(onClick = onPlayPause, modifier = Modifier.size(48.dp)) {
                if (ui.isBuffering && !ui.isPlaying) {
                    CircularProgressIndicator(Modifier.size(24.dp), color = MaterialTheme.volna.onMedia, strokeWidth = 2.dp)
                } else {
                    PlayPauseIcon(
                        ui.isPlaying, MaterialTheme.volna.onMedia,
                        Modifier.semantics { contentDescription = if (ui.isPlaying) "Пауза" else "Играть" }, size = 32.dp,
                    )
                }
            }
        }
        // тонкая линия прогресса внутри капсулы (значение сглажено и читается только в draw)
        val progress = rememberSmoothProgress(ui.progress)
        val brand = MaterialTheme.volna.brand
        Box(
            Modifier.align(Alignment.BottomStart).padding(horizontal = 26.dp).padding(bottom = 5.dp).fillMaxWidth().height(2.dp)
                .clip(CircleShape).drawBehind {
                    drawRect(Color.White.copy(alpha = 0.14f))
                    drawRect(Brush.horizontalGradient(brand), size = Size(size.width * progress.value, size.height))
                },
        )
    }
}
