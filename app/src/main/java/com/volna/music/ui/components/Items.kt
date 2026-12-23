package com.volna.music.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableFloatStateOf
import com.volna.music.ui.theme.LocalMotionEnabled
import com.volna.music.ui.theme.Motion
import kotlin.math.PI
import kotlin.math.sin
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import com.volna.music.domain.DownloadStatus
import com.volna.music.domain.model.AlbumSummary
import com.volna.music.domain.model.ArtistSummary
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.PlaylistSummary
import com.volna.music.domain.model.Section
import com.volna.music.domain.model.Track
import com.volna.music.ui.theme.TimeStyle
import com.volna.music.ui.theme.volna

/** Всё, что можно сделать с элементом полки. Экраны собирают это из навигации и ViewModel. */
class ItemActions(
    val playTrack: (Track, List<Track>) -> Unit = { _, _ -> },
    val openAlbum: (String) -> Unit = {},
    val openArtist: (String) -> Unit = {},
    val openPlaylist: (String) -> Unit = {},
    val openMore: (Section) -> Unit = {},
    val trackMenu: (Track) -> Unit = {},
    val openArtists: (List<com.volna.music.domain.model.ArtistRef>) -> Unit = {},
) {
    companion object { val None = ItemActions() }
}

@Composable
fun SectionHeader(
    title: String, modifier: Modifier = Modifier, subtitle: String? = null, onMore: (() -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 20.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Column(Modifier.weight(1f)) {
            if (subtitle != null) {
                Text(
                    subtitle.uppercase(), style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
            }
            Text(
                title, style = MaterialTheme.typography.headlineSmall.copy(fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.ExtraBold),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (onMore != null) {
            Text(
                "Ещё", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.clip(CircleShape).clickable(onClick = onMore).padding(horizontal = 12.dp, vertical = 8.dp)
                    .semantics { contentDescription = "Ещё: $title" },
            )
        }
    }
}

/** Горизонтальная полка. */
@Composable
fun Shelf(section: Section, actions: ItemActions, modifier: Modifier = Modifier) {
    if (section.items.isEmpty()) return
    val tracks = remember(section) { section.items.mapNotNull { (it as? BrowseItem.TrackItem)?.track } }
    Column(modifier) {
        SectionHeader(
            section.title, subtitle = section.subtitle,
            onMore = if (section.more != null) ({ actions.openMore(section) }) else null,
        )
        Spacer(Modifier.height(14.dp))
        val rowState = androidx.compose.foundation.lazy.rememberLazyListState()
        Box {
            LazyRow(
                state = rowState,
                modifier = Modifier.horizontalWheelScroll(rowState),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                itemsIndexed(section.items) { i, item ->
                    BrowseCard(
                        item, tracks, actions,
                        if (i < 5) Modifier.cascadeIn("shelf/${section.title}/${section.subtitle}/$i", i) else Modifier,
                    )
                }
            }
            ShelfArrows(rowState, Modifier.matchParentSize())
        }
    }
}

@Composable
fun BrowseCard(item: BrowseItem, queue: List<Track>, actions: ItemActions, modifier: Modifier = Modifier) {
    when (item) {
        is BrowseItem.TrackItem -> CoverCard(
            url = item.track.thumbnailUrl, seed = item.track.title,
            title = item.track.title, subtitle = item.track.artistsText,
            onClick = { actions.playTrack(item.track, queue.ifEmpty { listOf(item.track) }) },
            onLongClick = { actions.trackMenu(item.track) },
            modifier = modifier,
        )
        is BrowseItem.AlbumItem -> CoverCard(
            url = item.album.thumbnailUrl, seed = item.album.title, title = item.album.title,
            subtitle = listOfNotNull(item.album.type, item.album.year, item.album.artists.joinToString { it.name }.ifBlank { null })
                .joinToString(" · "),
            onClick = { actions.openAlbum(item.album.id) },
            modifier = modifier,
        )
        is BrowseItem.PlaylistItem -> CoverCard(
            url = item.playlist.thumbnailUrl, seed = item.playlist.title, title = item.playlist.title,
            subtitle = item.playlist.subtitle ?: "Плейлист",
            onClick = { actions.openPlaylist(item.playlist.id) },
            mosaic = true,
            modifier = modifier,
        )
        is BrowseItem.ArtistItem -> ArtistCircle(
            url = item.artist.thumbnailUrl, name = item.artist.name,
            subtitle = item.artist.subtitle, onClick = { actions.openArtist(item.artist.id) },
            modifier = modifier,
        )
    }
}

@Composable
fun CoverCard(
    url: String?, seed: String, title: String, subtitle: String?,
    onClick: () -> Unit, modifier: Modifier = Modifier, width: Dp = com.volna.music.ui.LocalCardWidth.current,
    onLongClick: (() -> Unit)? = null,
    mosaic: Boolean = false,
) {
    Column(modifier.width(width).clickableScale(onLongClick = onLongClick, onClick = onClick)) {
        if (mosaic) MosaicCover(url, seed, Modifier.size(width), RoundedCornerShape(22.dp))
        else Cover(url, seed, Modifier.size(width), RoundedCornerShape(22.dp))
        Spacer(Modifier.height(10.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (!subtitle.isNullOrBlank()) {
            Text(
                subtitle, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun ArtistCircle(
    url: String?, name: String, subtitle: String?, onClick: () -> Unit,
    modifier: Modifier = Modifier, size: Dp = com.volna.music.ui.LocalCardWidth.current.let { if (it == 164.dp) 128.dp else it * 0.78f },
) {
    Column(
        modifier.width(size).clickableScale(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Cover(url, name, Modifier.size(size), CircleShape)
        Spacer(Modifier.height(8.dp))
        Text(
            name, style = MaterialTheme.typography.titleSmall, maxLines = 1,
            overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                subtitle, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * Маленький «эквалайзер» у текущего трека: три полоски. Играет — ходят с разными периодами,
 * пауза — плавно опускаются в «покой». Один бесконечный цикл, значения читаются только в draw.
 */
@Composable
fun PlayingBars(active: Boolean, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    val motion = LocalMotionEnabled.current
    val live by animateFloatAsState(if (active) 1f else 0f, tween(Motion.Medium), label = "barsLive")
    val frozen = LocalWaveFrozenTime.current
    // Бесконечный переход живёт, только пока бары играют или ещё опускаются (live > 0); на паузе кадры не крутятся.
    val running = active || live > 0.001f
    val phase: State<Float> = if (frozen != null || !motion || !running) {
        remember(frozen, motion, running) { mutableFloatStateOf(frozen ?: 0f) }
    } else if (com.volna.music.ui.LocalDesktopUi.current) {
        // desktop: маленькая декоративная анимация не чаще 30 к/с, окно без фокуса — реже, свёрнутое и в трее — стоит
        val c = rememberThrottledClock(rememberAppStarted())
        remember { derivedStateOf { (c.value / 1.5f * (2 * PI).toFloat()) % (2 * PI).toFloat() } }
    } else {
        rememberInfiniteTransition(label = "bars").animateFloat(
            0f, (2 * PI).toFloat(), infiniteRepeatable(tween(1500, easing = LinearEasing), RepeatMode.Restart), label = "barsPhase",
        )
    }
    Box(
        modifier.size(18.dp).drawBehind {
            val w = size.width / 5f
            val ph = phase.value
            val k = live
            val rest = floatArrayOf(0.40f, 0.70f, 0.50f)
            for (i in 0 until 3) {
                // разные целые кратные частоты — цикл бесшовный
                val wave = 0.5f + 0.5f * sin(ph * (i + 2) + i * 1.9f)
                val moving = 0.28f + 0.72f * wave
                val hFrac = rest[i] + (moving - rest[i]) * k
                val h = size.height * hFrac
                drawRoundRect(color, Offset(i * 2 * w, size.height - h), Size(w, h), CornerRadius(w / 2))
            }
        },
    )
}

@Composable
fun DownloadBadge(status: DownloadStatus?, progress: Float = 0f, modifier: Modifier = Modifier) {
    when (status) {
        DownloadStatus.DONE -> Icon(
            Icons.Rounded.CheckCircle, "Скачано", modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary,
        )
        DownloadStatus.DOWNLOADING -> CircularProgressIndicator(
            progress = { progress.coerceIn(0.03f, 1f) }, modifier = modifier.size(16.dp).semantics { contentDescription = "Скачивается" },
            strokeWidth = 2.dp,
        )
        DownloadStatus.QUEUED, DownloadStatus.PAUSED -> Icon(
            Icons.Rounded.Download, "В очереди на скачивание", modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        DownloadStatus.FAILED -> Icon(
            Icons.Rounded.Error, "Ошибка скачивания", modifier.size(16.dp), tint = MaterialTheme.colorScheme.error,
        )
        null -> Unit
    }
}

@Composable
fun TrackRow(
    track: Track,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onMore: (() -> Unit)? = null,
    isCurrent: Boolean = false,
    isPlaying: Boolean = false,
    index: Int? = null,
    downloadStatus: DownloadStatus? = null,
    downloadProgress: Float = 0f,
    showCover: Boolean = true,
    trailing: @Composable (() -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth()
            .clickable(onClick = onClick)
            .let { m -> if (onMore != null) m.onSecondaryClick(onMore) else m }
            .onHoverRest(track.videoId)
            .padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (index != null) {
            Box(Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
                if (isCurrent) PlayingBars(isPlaying)
                else Text(
                    "$index", style = TimeStyle, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (showCover) {
            Box(contentAlignment = Alignment.Center) {
                Cover(track.thumbnailUrl, track.title, Modifier.size(56.dp), RoundedCornerShape(14.dp))
                if (isCurrent && index == null) {
                    Box(
                        Modifier.size(56.dp).clip(RoundedCornerShape(14.dp)).background(Color.Black.copy(alpha = 0.45f)),
                        contentAlignment = Alignment.Center,
                    ) { PlayingBars(isPlaying, color = Color.White) }
                }
            }
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            // в списке прокручивается только текущий трек: бегущие строки во всех строках отвлекали бы
            ScrollingText(
                track.title, style = MaterialTheme.typography.titleMedium,
                color = if (isCurrent) MaterialTheme.volna.accentText else MaterialTheme.colorScheme.onSurface,
                active = isCurrent,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (downloadStatus != null) {
                    DownloadBadge(downloadStatus, downloadProgress)
                    Spacer(Modifier.width(4.dp))
                }
                if (track.isExplicit) {
                    Box(
                        Modifier.clip(RoundedCornerShape(3.dp)).background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f))
                            .padding(horizontal = 4.dp),
                    ) { Text("E", style = MaterialTheme.typography.labelSmall) }
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    track.artistsText.ifBlank { if (track.isVideo) "Видео" else "" },
                    style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (com.volna.music.ui.LocalWideRows.current && trailing == null) {
            val albumTitle = track.album?.title
            if (albumTitle != null) Text(
                albumTitle, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.8f).padding(horizontal = 12.dp),
            ) else Spacer(Modifier.weight(0.8f))
        }
        if (track.durationMs != null && trailing == null) {
            Text(
                formatDuration(track.durationMs!!), style = TimeStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp),
            )
        }
        trailing?.invoke()
        if (onMore != null) {
            IconButton(onClick = onMore) {
                Icon(Icons.Rounded.MoreVert, "Меню трека ${track.title}", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Строка результата/списка для любого BrowseItem. */
@Composable
fun BrowseItemRow(item: BrowseItem, queue: List<Track>, actions: ItemActions, modifier: Modifier = Modifier) {
    when (item) {
        is BrowseItem.TrackItem -> TrackRow(
            item.track, onClick = { actions.playTrack(item.track, queue.ifEmpty { listOf(item.track) }) },
            modifier = modifier, onMore = { actions.trackMenu(item.track) },
        )
        is BrowseItem.AlbumItem -> EntityRow(
            item.album.thumbnailUrl, item.album.title,
            listOfNotNull(item.album.type ?: "Альбом", item.album.artists.joinToString { it.name }.ifBlank { null }, item.album.year).joinToString(" · "),
            RoundedCornerShape(14.dp), { actions.openAlbum(item.album.id) }, modifier,
        )
        is BrowseItem.PlaylistItem -> EntityRow(
            item.playlist.thumbnailUrl, item.playlist.title, item.playlist.subtitle ?: "Плейлист",
            RoundedCornerShape(14.dp), { actions.openPlaylist(item.playlist.id) }, modifier, mosaic = true,
        )
        is BrowseItem.ArtistItem -> EntityRow(
            item.artist.thumbnailUrl, item.artist.name, item.artist.subtitle ?: "Исполнитель",
            CircleShape, { actions.openArtist(item.artist.id) }, modifier,
        )
    }
}

@Composable
fun EntityRow(
    url: String?, title: String, subtitle: String?, shape: androidx.compose.ui.graphics.Shape,
    onClick: () -> Unit, modifier: Modifier = Modifier,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    mosaic: Boolean = false,
    trailing: @Composable (() -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (mosaic) MosaicCover(url, title, Modifier.size(56.dp), shape) else Cover(url, title, Modifier.size(56.dp), shape, icon = icon)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        trailing?.invoke()
    }
}
