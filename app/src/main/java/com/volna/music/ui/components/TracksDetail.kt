package com.volna.music.ui.components

import androidx.compose.foundation.border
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight

/** Пункт выпадающего меню в верхней панели. */
class OverflowAction(val label: String, val onClick: () -> Unit)

/** Круглая кнопка поверх контента (назад, меню). */
@Composable
fun FloatingIconButton(onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier.size(46.dp).glass(CircleShape, density = 0.5f, onMedia = true),
        contentAlignment = Alignment.Center,
    ) { IconButton(onClick = onClick, Modifier.size(46.dp)) { content() } }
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
        modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background.copy(alpha = alpha * 0.92f)).padding(top = top),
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

/** Заголовок экрана альбома/плейлиста/«Мне нравится»: крупная обложка со свечением, название, действия. */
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
    coverIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    onSubtitleClick: (() -> Unit)? = null,
) {
    val palette = rememberCoverPalette(coverUrl, title)
    val glow = palette.dominant.aura(0.4f, 0.7f)
    val glowOn = MaterialTheme.volna.glow
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Column(
        modifier.fillMaxWidth()
            .drawBehind {
                if (!glowOn) return@drawBehind
                val c = androidx.compose.ui.geometry.Offset(size.width / 2, statusTop.toPx() + 56.dp.toPx() + 130.dp.toPx())
                val r = size.width * 0.95f
                drawCircle(Brush.radialGradient(listOf(glow.copy(alpha = 0.75f), Color.Transparent), c, r), r, c)
            }
            .padding(top = statusTop + 56.dp, bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Cover(coverUrl, title, Modifier.size(264.dp), RoundedCornerShape(34.dp), icon = coverIcon)
        Spacer(Modifier.height(24.dp))
        Text(
            title, style = MaterialTheme.typography.headlineMedium.copy(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.ExtraBold),
            textAlign = TextAlign.Center, maxLines = 3,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 24.dp),
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                subtitle, style = MaterialTheme.typography.titleMedium,
                color = if (MaterialTheme.volna.isDark) MaterialTheme.volna.onMediaVariant else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = (if (onSubtitleClick != null) Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onSubtitleClick) else Modifier)
                    .padding(horizontal = 24.dp, vertical = 4.dp),
            )
        }
        if (!meta.isNullOrBlank()) {
            Text(
                meta, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp),
            )
        }
        Spacer(Modifier.height(20.dp))
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (onDownload != null) GlassIconButton(Icons.Rounded.Download, "Скачать", onDownload)
            extraActions()
            Spacer(Modifier.weight(1f))
            GlassIconButton(Icons.Rounded.Shuffle, "Перемешать и играть", onShuffle)
            Box(
                Modifier.size(64.dp).clip(CircleShape).background(Color.White)
                    .then(whiteButtonBorder?.let { Modifier.border(it, CircleShape) } ?: Modifier).clickableScale(onClick = onPlay),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.PlayArrow, "Играть", Modifier.size(36.dp), tint = Color(0xFF0A0A0C)) }
        }
        Spacer(Modifier.height(8.dp))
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
    coverIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    footer: LazyListScope.() -> Unit = {},
    onSubtitleClick: (() -> Unit)? = null,
) {
    val state = rememberLazyListState()
    val bottom = LocalChromeBottomPadding.current
    if (onNearEnd != null) {
        val nearEnd by remember { derivedStateOf { state.layoutInfo.let { it.visibleItemsInfo.lastOrNull()?.index ?: 0 } >= it_total(state) - 4 } }
        androidx.compose.runtime.LaunchedEffect(nearEnd) { if (nearEnd) onNearEnd() }
    }
    val wide = com.volna.music.ui.LocalWideRows.current
    if (wide) {
        // desktop, широкое окно: слева обложка и информация, справа таблица треков на всю ширину
        Box(modifier.fillMaxSize()) {
            Row(Modifier.fillMaxSize().padding(top = 64.dp)) {
                Column(Modifier.width(360.dp).fillMaxHeight().verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(start = 24.dp, end = 16.dp, bottom = 16.dp)) {
                    TracksHeaderWide(
                        title = title, coverUrl = coverUrl, meta = meta, subtitle = subtitle,
                        onPlay = { onPlay(null) }, onShuffle = onShuffle, onDownload = onDownload, extraActions = extraActions,
                        coverIcon = coverIcon, onSubtitleClick = onSubtitleClick,
                    )
                }
                LazyColumn(state = state, modifier = Modifier.weight(1f).fillMaxHeight(), contentPadding = PaddingValues(bottom = bottom + 16.dp, end = 8.dp)) {
                    if (load is Load.Ready && load.data.isNotEmpty()) item(key = "cols") { TrackTableHeader(numbered) }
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
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                BackButton(onBack)
                Spacer(Modifier.weight(1f))
                OverflowButton(overflow)
            }
        }
        return
    }
    Box(modifier.fillMaxSize()) {
        LazyColumn(state = state, contentPadding = PaddingValues(bottom = bottom + 16.dp)) {
            item(key = "header") {
                TracksHeader(
                    title = title, coverUrl = coverUrl, meta = meta, subtitle = subtitle,
                    onPlay = { onPlay(null) }, onShuffle = onShuffle, onDownload = onDownload, extraActions = extraActions, coverIcon = coverIcon,
                    onSubtitleClick = onSubtitleClick,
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
                            modifier = if (i < 10) Modifier.cascadeIn("tracks/${t.videoId}#$i", i) else Modifier,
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

/** Шапка таблицы треков (широкое окно). */
@Composable
internal fun TrackTableHeader(numbered: Boolean) {
    val c = MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (numbered) Text("#", style = MaterialTheme.typography.labelMedium, color = c, modifier = Modifier.width(28.dp))
        Text("Название", style = MaterialTheme.typography.labelMedium, color = c, modifier = Modifier.weight(1f).padding(start = if (numbered) 0.dp else 68.dp))
        Text("Альбом", style = MaterialTheme.typography.labelMedium, color = c, modifier = Modifier.weight(0.8f).padding(horizontal = 12.dp))
        Text("Время", style = MaterialTheme.typography.labelMedium, color = c, modifier = Modifier.padding(horizontal = 8.dp))
        Spacer(Modifier.width(48.dp))
    }
    Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp).height(1.dp).background(c.copy(alpha = 0.18f)))
}

/** Боковая шапка альбома/плейлиста для широкого окна: обложка, название, действия, всё по левому краю. */
@Composable
private fun TracksHeaderWide(
    title: String, coverUrl: String?, meta: String?, subtitle: String?, onPlay: () -> Unit, onShuffle: () -> Unit,
    onDownload: (() -> Unit)?, extraActions: @Composable () -> Unit, coverIcon: androidx.compose.ui.graphics.vector.ImageVector?,
    onSubtitleClick: (() -> Unit)?,
) {
    Column {
        Cover(coverUrl, title, Modifier.fillMaxWidth().aspectRatio(1f), RoundedCornerShape(28.dp), icon = coverIcon)
        Spacer(Modifier.height(20.dp))
        Text(
            title, style = MaterialTheme.typography.headlineMedium.copy(fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.ExtraBold),
            maxLines = 3, overflow = TextOverflow.Ellipsis,
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                subtitle, style = MaterialTheme.typography.titleMedium,
                color = if (MaterialTheme.volna.isDark) MaterialTheme.volna.onMediaVariant else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = (if (onSubtitleClick != null) Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onSubtitleClick) else Modifier).padding(vertical = 4.dp),
            )
        }
        if (!meta.isNullOrBlank()) Text(meta, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(18.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                Modifier.size(60.dp).clip(CircleShape).background(Color.White)
                    .then(whiteButtonBorder?.let { Modifier.border(it, CircleShape) } ?: Modifier).clickableScale(onClick = onPlay),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.PlayArrow, "Играть", Modifier.size(34.dp), tint = Color(0xFF0A0A0C)) }
            GlassIconButton(Icons.Rounded.Shuffle, "Перемешать и играть", onShuffle)
            if (onDownload != null) GlassIconButton(Icons.Rounded.Download, "Скачать", onDownload)
            extraActions()
        }
    }
}
