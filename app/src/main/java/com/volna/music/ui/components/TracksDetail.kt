package com.volna.music.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.volna.music.domain.DownloadItem
import com.volna.music.domain.model.Track
import com.volna.music.ui.theme.volna

/** Пункт выпадающего меню в верхней панели. */
class OverflowAction(val label: String, val onClick: () -> Unit)

/** Круглая кнопка поверх контента (назад, меню). */
@Composable
fun FloatingIconButton(onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier.size(44.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.38f)),
        contentAlignment = Alignment.Center,
    ) { IconButton(onClick = onClick, Modifier.size(44.dp)) { content() } }
}

@Composable
fun BackButton(onBack: () -> Unit, modifier: Modifier = Modifier) {
    FloatingIconButton(onBack, modifier) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Назад", tint = Color.White) }
}

@Composable
fun OverflowButton(actions: List<OverflowAction>, modifier: Modifier = Modifier) {
    if (actions.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        FloatingIconButton({ open = true }) { Icon(Icons.Rounded.MoreVert, "Ещё", tint = Color.White) }
        DropdownMenu(open, { open = false }) {
            actions.forEach { a -> DropdownMenuItem(text = { Text(a.label) }, onClick = { open = false; a.onClick() }) }
        }
    }
}

/** Верхняя панель, фон которой проявляется при прокрутке. */
@Composable
fun FadingTopBar(
    title: String, state: LazyListState, onBack: () -> Unit, actions: List<OverflowAction>, modifier: Modifier = Modifier,
    revealAfterItems: Int = 1,
) {
    val alpha by remember(state) {
        derivedStateOf {
            if (state.firstVisibleItemIndex >= revealAfterItems) 1f
            else (state.firstVisibleItemScrollOffset / 400f).coerceIn(0f, 1f).let { if (state.firstVisibleItemIndex > 0) 1f else it }
        }
    }
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Box(
        modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface.copy(alpha = alpha)).padding(top = top),
    ) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            BackButton(onBack)
            Text(
                title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha),
                textAlign = TextAlign.Start,
            )
            OverflowButton(actions)
        }
    }
}

/** Заголовок экрана альбома/плейлиста/«Мне нравится». */
@Composable
fun TracksHeader(
    title: String,
    coverUrl: String?,
    meta: String?,
    subtitle: String?,
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
    onDownload: (() -> Unit)?,
    modifier: Modifier = Modifier,
    extraActions: @Composable () -> Unit = {},
    coverIcon: androidx.compose.ui.graphics.vector.ImageVector = Icons.Rounded.MusicNote,
) {
    val palette = rememberCoverPalette(coverUrl, title)
    val top = palette.dominant.toBackgroundTone(0.28f, 0.6f)
    val bg = MaterialTheme.colorScheme.background
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Column(
        modifier.fillMaxWidth()
            .background(Brush.verticalGradient(listOf(top, bg)))
            .padding(top = statusTop + 56.dp, bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Cover(
            coverUrl, title, Modifier.size(240.dp).drawBehind {
                drawRoundRect(
                    palette.dominant.copy(alpha = 0.35f),
                    topLeft = androidx.compose.ui.geometry.Offset(12.dp.toPx(), 20.dp.toPx()),
                    size = this.size.copy(width = this.size.width - 24.dp.toPx()),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(20.dp.toPx()),
                )
            },
            RoundedCornerShape(20.dp), icon = coverIcon,
        )
        Spacer(Modifier.height(20.dp))
        Text(
            title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, maxLines = 3,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 24.dp),
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                subtitle, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 2.dp),
            )
        }
        if (!meta.isNullOrBlank()) {
            Text(
                meta, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp),
            )
        }
        Spacer(Modifier.height(16.dp))
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (onDownload != null) {
                IconButton(onClick = onDownload) { Icon(Icons.Rounded.Download, "Скачать", Modifier.size(26.dp)) }
            }
            extraActions()
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onShuffle) { Icon(Icons.Rounded.Shuffle, "Перемешать и играть", Modifier.size(26.dp)) }
            Box(
                Modifier.size(56.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary).clickableScale(onClick = onPlay),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.PlayArrow, "Играть", Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onPrimary) }
        }
    }
}

/** Общий экран «шапка + список треков» для альбома, плейлиста и «Мне нравится». */
@Composable
fun TracksDetailScreen(
    title: String,
    topBarTitle: String,
    coverUrl: String?,
    subtitle: String?,
    meta: String?,
    load: Load<List<Track>>,
    onBack: () -> Unit,
    onPlay: (Track?) -> Unit,
    onShuffle: () -> Unit,
    onDownload: (() -> Unit)?,
    onTrackMenu: (Track) -> Unit,
    onRetry: () -> Unit,
    currentVideoId: String?,
    isPlaying: Boolean,
    downloads: Map<String, DownloadItem>,
    overflow: List<OverflowAction>,
    modifier: Modifier = Modifier,
    numbered: Boolean = true,
    extraActions: @Composable () -> Unit = {},
    onNearEnd: (() -> Unit)? = null,
    coverIcon: androidx.compose.ui.graphics.vector.ImageVector = Icons.Rounded.MusicNote,
    footer: LazyListScope.() -> Unit = {},
) {
    val state = rememberLazyListState()
    val bottom = LocalChromeBottomPadding.current
    if (onNearEnd != null) {
        val nearEnd by remember { derivedStateOf { state.layoutInfo.let { it.visibleItemsInfo.lastOrNull()?.index ?: 0 } >= it_total(state) - 4 } }
        androidx.compose.runtime.LaunchedEffect(nearEnd) { if (nearEnd) onNearEnd() }
    }
    Box(modifier.fillMaxSize()) {
        LazyColumn(state = state, contentPadding = PaddingValues(bottom = bottom + 16.dp)) {
            item(key = "header") {
                TracksHeader(
                    title = title, coverUrl = coverUrl, meta = meta, subtitle = subtitle,
                    onPlay = { onPlay(null) }, onShuffle = onShuffle, onDownload = onDownload, extraActions = extraActions, coverIcon = coverIcon,
                )
            }
            when (load) {
                Load.Loading -> item { ListSkeleton(6, Modifier.padding(top = 8.dp)) }
                is Load.Error -> item { ErrorState(load.message, onRetry) }
                is Load.Ready -> {
                    if (load.data.isEmpty()) item { EmptyState(Icons.Rounded.PlayArrow, "Здесь пока нет треков") }
                    itemsIndexed(load.data, key = { i, t -> "${t.videoId}#$i" }) { i, t ->
                        val d = downloads[t.videoId]
                        TrackRow(
                            t, onClick = { onPlay(t) }, onMore = { onTrackMenu(t) },
                            isCurrent = t.videoId == currentVideoId, isPlaying = isPlaying,
                            index = if (numbered) i + 1 else null, showCover = !numbered,
                            downloadStatus = d?.status, downloadProgress = d?.progress ?: 0f,
                        )
                    }
                }
            }
            footer()
        }
        FadingTopBar(topBarTitle, state, onBack, overflow, Modifier.align(Alignment.TopCenter))
    }
}

private fun it_total(state: LazyListState): Int = state.layoutInfo.totalItemsCount
