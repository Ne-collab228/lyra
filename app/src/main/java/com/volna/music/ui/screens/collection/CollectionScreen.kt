package com.volna.music.ui.screens.collection

import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.widthIn
import com.volna.music.ui.components.CoverCard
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.volna.music.ui.components.popIn
import com.volna.music.ui.components.cascadeIn
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.volna.music.domain.DownloadItem
import com.volna.music.domain.DownloadStatus
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.Track
import com.volna.music.ui.components.DownloadBadge
import com.volna.music.ui.components.EmptyState
import com.volna.music.ui.components.EntityRow
import com.volna.music.ui.components.ErrorState
import com.volna.music.ui.components.ItemActions
import com.volna.music.ui.components.ListSkeleton
import com.volna.music.ui.components.Load
import com.volna.music.ui.components.LocalChromeBottomPadding
import com.volna.music.ui.components.LocalReselectTick
import com.volna.music.ui.components.PillChip
import com.volna.music.ui.components.SectionHeader
import com.volna.music.ui.components.ScreenTitle
import com.volna.music.ui.components.GlassIconButton
import com.volna.music.ui.components.glass
import com.volna.music.ui.theme.Aura
import com.volna.music.ui.components.TrackRow
import com.volna.music.ui.components.WaveIcon
import com.volna.music.ui.components.clickableScale
import com.volna.music.ui.components.formatBytes
import com.volna.music.ui.components.tracksCountText
import com.volna.music.ui.navigation.ActionsViewModel
import com.volna.music.ui.navigation.CollectionTab
import com.volna.music.ui.navigation.LocalNavigator
import com.volna.music.ui.navigation.Route
import com.volna.music.ui.navigation.rememberItemActions
import com.volna.music.ui.theme.Lagoon
import com.volna.music.ui.theme.volna

@Composable
fun CollectionScreen(
    vm: CollectionViewModel = hiltViewModel(),
    actionsVm: ActionsViewModel = hiltViewModel(),
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val now by actionsVm.now.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val itemActions = rememberItemActions()
    CollectionContent(
        ui = ui, nowVideoId = now.videoId, nowPlaying = now.isPlaying, actions = itemActions,
        onTab = vm::select, onRetry = vm::retry,
        onOpenLiked = { nav.push(Route.Liked) }, onPlayLiked = vm::playLiked, onFavoriteWave = vm::favoriteWave,
        onLogin = { nav.push(Route.Login) },
        onCreatePlaylist = vm::createPlaylist,
        onPlayDownload = vm::playDownload, onPlayAllDownloads = vm::playAllDownloads,
        onRemoveDownloads = vm::removeDownloads, onTrackMenu = vm::menu,
        onOpenStats = { nav.push(Route.Stats) },
    )
}

@Composable
fun CollectionContent(
    ui: CollectionUi,
    nowVideoId: String?,
    nowPlaying: Boolean,
    actions: ItemActions,
    onTab: (CollectionTab) -> Unit,
    onRetry: () -> Unit,
    onOpenLiked: () -> Unit,
    onPlayLiked: () -> Unit,
    onFavoriteWave: () -> Unit,
    onLogin: () -> Unit,
    onCreatePlaylist: (String) -> Unit,
    onPlayDownload: (Track) -> Unit,
    onPlayAllDownloads: (Boolean) -> Unit,
    onRemoveDownloads: (List<String>) -> Unit,
    onTrackMenu: (Track) -> Unit,
    modifier: Modifier = Modifier,
    onOpenStats: () -> Unit = {},
) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottom = LocalChromeBottomPadding.current
    val listState = rememberLazyListState()
    val tick = LocalReselectTick.current
    LaunchedEffect(tick) { if (tick > 0) listState.animateScrollToItem(0) }
    var creating by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    // desktop (широкое окно): плейлисты и альбомы — сеткой крупных обложек на всю ширину; остальные вкладки — колонкой по центру
    val desktop = com.volna.music.ui.LocalDesktopUi.current
    val grid = desktop && com.volna.music.ui.LocalWideRows.current && (ui.tab == CollectionTab.Playlists || ui.tab == CollectionTab.Albums)
    val headW = if (grid) Modifier.widthIn(max = 1100.dp) else Modifier
    androidx.compose.foundation.layout.Box(modifier.fillMaxSize().padding(top = top), contentAlignment = Alignment.TopCenter) {
    Column(Modifier.then(if (desktop && !grid) Modifier.widthIn(max = 1100.dp) else Modifier).fillMaxSize()) {
        ScreenTitle("Коллекция") {
            if (!ui.guest) GlassIconButton(Icons.Rounded.Add, "Создать плейлист", { creating = true })
        }
        LazyColumn(state = listState, contentPadding = PaddingValues(bottom = bottom + 16.dp)) {
            item(key = "liked") {
                LikedCard(ui, onOpenLiked, onPlayLiked, onFavoriteWave, headW.padding(horizontal = 16.dp))
            }
            item(key = "stats") {
                com.volna.music.ui.screens.stats.StatsEntryCard(onOpenStats, headW.padding(start = 16.dp, end = 16.dp, top = 12.dp))
            }
            item(key = "chips") {
                LazyRow(
                    modifier = headW,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(CollectionTab.entries.filter { it != CollectionTab.Downloads || com.volna.music.ui.Features.downloads }) { t -> PillChip(t.title, ui.tab == t, { onTab(t) }, height = 40.dp) }
                }
            }
            tabItems(grid, ui, nowVideoId, nowPlaying, actions, onRetry, onLogin, onPlayDownload, onPlayAllDownloads, { confirmClear = true }, onRemoveDownloads, onTrackMenu)
        }
    }
    }
    if (creating) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            modifier = Modifier.popIn(),
            onDismissRequest = { creating = false },
            title = { Text("Новый плейлист") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true, placeholder = { Text("Название") }) },
            confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onCreatePlaylist(name.trim()); creating = false }) { Text("Создать") } },
            dismissButton = { TextButton(onClick = { creating = false }) { Text("Отмена") } },
        )
    }
    if (confirmClear) {
        AlertDialog(
            modifier = Modifier.popIn(),
            onDismissRequest = { confirmClear = false },
            title = { Text("Удалить все загрузки?") },
            text = { Text("Скачанные треки (${ui.downloads.size}) будут удалены с устройства. Это освободит ${formatBytes(ui.usedBytes)}.") },
            confirmButton = {
                TextButton(onClick = { onRemoveDownloads(ui.downloads.map { it.track.videoId }); confirmClear = false }) { Text("Удалить") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Отмена") } },
        )
    }
}

@Composable
private fun LikedCard(ui: CollectionUi, onOpen: () -> Unit, onPlay: () -> Unit, onWave: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().height(92.dp).clip(RoundedCornerShape(30.dp))
                .glass(RoundedCornerShape(30.dp), density = 0.35f, onMedia = true)
                .background(Brush.linearGradient(Aura.Brand.map { it.copy(alpha = 0.50f) }))
                .clickableScale(onClick = onOpen).padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.ThumbUp, null, tint = androidx.compose.ui.graphics.Color.White, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("Мне нравится", style = MaterialTheme.typography.titleLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.ExtraBold), color = androidx.compose.ui.graphics.Color.White)
                Text(
                    if (ui.checking) "Проверяю вход…" else if (ui.sessionExpired) "Вход больше не действует" else if (ui.guest) "Войдите, чтобы увидеть лайки" else ui.likedCount?.let { tracksCountText(it) } ?: "Загрузка…",
                    style = MaterialTheme.typography.bodyMedium, color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.85f),
                )
            }
            if (!ui.guest) {
                Box(
                    Modifier.size(56.dp).clip(CircleShape).background(androidx.compose.ui.graphics.Color.White).clickableScale(onClick = onPlay),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.PlayArrow, "Играть «Мне нравится»", tint = androidx.compose.ui.graphics.Color(0xFF0A0A0C)) }
            }
        }
        if (!ui.guest) {
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.glass(CircleShape, density = 0.45f).clickableScale(onClick = onWave)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(WaveIcon, null, Modifier.size(18.dp), tint = MaterialTheme.volna.accentText)
                Spacer(Modifier.width(8.dp))
                Text("Волна по любимому", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.tabItems(
    grid: Boolean, ui: CollectionUi, nowVideoId: String?, nowPlaying: Boolean, actions: ItemActions,
    onRetry: () -> Unit, onLogin: () -> Unit,
    onPlayDownload: (Track) -> Unit, onPlayAll: (Boolean) -> Unit, onClearAll: () -> Unit,
    onRemove: (List<String>) -> Unit, onTrackMenu: (Track) -> Unit,
) {
    val tab = ui.tab
    if (tab == CollectionTab.Downloads) {
        downloadsItems(ui, nowVideoId, nowPlaying, onPlayDownload, onPlayAll, onClearAll, onRemove)
        return
    }
    if (ui.guest || tab in ui.needsLogin) {
        item(key = "login") {
            if (ui.checking) EmptyState(
                Icons.Rounded.Lock, "Проверяю вход…", "Это может занять до полутора минут",
            ) else if (ui.sessionExpired) EmptyState(
                Icons.Rounded.Lock, "Вход больше не действует",
                "YouTube перестал принимать вход в этом приложении. Плейлисты и лайки остались в аккаунте — войдите снова",
                actionLabel = "Войти снова", onAction = onLogin,
            ) else EmptyState(
                Icons.Rounded.Lock, "Нужен вход в аккаунт",
                "Войдите через YouTube Music, чтобы здесь появились ваши плейлисты, альбомы, артисты и история",
                actionLabel = "Войти", onAction = onLogin,
            )
        }
        return
    }
    when (tab) {
        CollectionTab.Playlists -> loadItems(ui.playlists, onRetry, Icons.Rounded.LibraryMusic, "Плейлистов пока нет", "Создайте первый кнопкой «+»") { list ->
            if (grid) item(key = "grid_pl") {
                CoverGrid(list.map { p -> GridEntry(p.id, p.thumbnailUrl, p.title, p.subtitle ?: "Плейлист", true) { actions.openPlaylist(p.id) } })
            } else items(list, key = { "pl_" + it.id }) { p ->
                EntityRow(p.thumbnailUrl, p.title, p.subtitle ?: "Плейлист", RoundedCornerShape(14.dp), { actions.openPlaylist(p.id) }, mosaic = true)
            }
        }
        CollectionTab.Albums -> loadItems(ui.albums, onRetry, Icons.Rounded.Album, "Альбомов пока нет", "Сохраняйте альбомы, и они появятся здесь") { list ->
            if (grid) item(key = "grid_al") {
                CoverGrid(list.map { a -> GridEntry(a.id, a.thumbnailUrl, a.title, listOfNotNull(a.artists.joinToString { it.name }.ifBlank { null }, a.year).joinToString(" · "), false) { actions.openAlbum(a.id) } })
            } else items(list, key = { "al_" + it.id }) { a ->
                EntityRow(a.thumbnailUrl, a.title, listOfNotNull(a.artists.joinToString { it.name }.ifBlank { null }, a.year).joinToString(" · "), RoundedCornerShape(14.dp), { actions.openAlbum(a.id) })
            }
        }
        CollectionTab.Artists -> loadItems(ui.artists, onRetry, Icons.Rounded.Person, "Артистов пока нет", "Подписывайтесь на артистов, и они появятся здесь") { list ->
            items(list, key = { "ar_" + it.id }) { a ->
                EntityRow(a.thumbnailUrl, a.name, a.subtitle ?: "Исполнитель", CircleShape, { actions.openArtist(a.id) })
            }
        }
        CollectionTab.History -> loadItems(ui.history, onRetry, Icons.Rounded.History, "История пуста", "Здесь появятся прослушанные треки") { sections ->
            sections.forEachIndexed { si, s ->
                item(key = "hh_$si") { SectionHeader(s.title, Modifier.padding(top = 8.dp, bottom = 4.dp)) }
                val tracks = s.items.mapNotNull { (it as? BrowseItem.TrackItem)?.track }
                items(tracks.size, key = { "ht_${si}_$it" }) { i ->
                    val t = tracks[i]
                    TrackRow(t, onClick = { actions.playTrack(t, tracks) }, onMore = { onTrackMenu(t) }, isCurrent = t.videoId == nowVideoId, isPlaying = nowPlaying)
                }
            }
        }
        CollectionTab.Downloads -> Unit
    }
}

private fun <T> androidx.compose.foundation.lazy.LazyListScope.loadItems(
    load: Load<List<T>>, onRetry: () -> Unit,
    emptyIcon: androidx.compose.ui.graphics.vector.ImageVector, emptyTitle: String, emptyText: String,
    content: androidx.compose.foundation.lazy.LazyListScope.(List<T>) -> Unit,
) {
    when (load) {
        Load.Loading -> item(key = "skeleton") { ListSkeleton(6) }
        is Load.Error -> item(key = "error") { ErrorState(load.message, onRetry) }
        is Load.Ready -> if (load.data.isEmpty()) item(key = "empty") { EmptyState(emptyIcon, emptyTitle, emptyText) } else content(load.data)
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.downloadsItems(
    ui: CollectionUi, nowVideoId: String?, nowPlaying: Boolean,
    onPlay: (Track) -> Unit, onPlayAll: (Boolean) -> Unit, onClearAll: () -> Unit, onRemove: (List<String>) -> Unit,
) {
    item(key = "dl_summary") { StorageSummary(ui, Modifier.padding(horizontal = 16.dp)) }
    if (ui.downloads.isEmpty()) {
        item(key = "dl_empty") {
            EmptyState(Icons.Rounded.Download, "Скачанного пока нет", "Нажмите «Скачать» у трека, альбома или плейлиста — музыка будет играть без сети")
        }
        return
    }
    item(key = "dl_actions") {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.clip(CircleShape).background(androidx.compose.ui.graphics.Color.White)
                    .then(com.volna.music.ui.components.whiteButtonBorder?.let { Modifier.border(it, CircleShape) } ?: Modifier).clickableScale { onPlayAll(false) }.padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.PlayArrow, null, Modifier.size(20.dp), tint = androidx.compose.ui.graphics.Color(0xFF0A0A0C))
                Spacer(Modifier.width(6.dp))
                Text("Слушать", style = MaterialTheme.typography.labelLarge, color = androidx.compose.ui.graphics.Color(0xFF0A0A0C))
            }
            IconButton(onClick = { onPlayAll(true) }) { Icon(Icons.Rounded.Shuffle, "Перемешать скачанное") }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onClearAll) { Text("Удалить все") }
        }
    }
    items(ui.downloads, key = { "dl_" + it.track.videoId }) { item -> DownloadRow(item, nowVideoId, nowPlaying, onPlay, onRemove) }
}

@Composable
private fun StorageSummary(ui: CollectionUi, modifier: Modifier = Modifier) {
    val limitBytes = ui.limitMb * 1024L * 1024L
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).glass(RoundedCornerShape(28.dp), density = 0.45f).padding(20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Download, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Занято: ${formatBytes(ui.usedBytes)}", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (ui.limitMb == 0) "Лимит памяти не задан" else "Лимит: ${if (ui.limitMb >= 1024) "${ui.limitMb / 1024} ГБ" else "${ui.limitMb} МБ"}",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(tracksCountText(ui.downloads.count { it.status == DownloadStatus.DONE }), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (limitBytes > 0) {
            Spacer(Modifier.height(12.dp))
            LinearProgressIndicator(progress = { (ui.usedBytes.toFloat() / limitBytes).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun DownloadRow(item: DownloadItem, nowVideoId: String?, nowPlaying: Boolean, onPlay: (Track) -> Unit, onRemove: (List<String>) -> Unit) {
    TrackRow(
        item.track, onClick = { if (item.status == DownloadStatus.DONE) onPlay(item.track) },
        isCurrent = item.track.videoId == nowVideoId, isPlaying = nowPlaying,
        downloadStatus = item.status, downloadProgress = item.progress,
        trailing = {
            if (item.status == DownloadStatus.DONE) Text(formatBytes(item.bytes), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            else if (item.status == DownloadStatus.FAILED) Text("Ошибка", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
            else Text("${(item.progress * 100).toInt()}%", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            IconButton(onClick = { onRemove(listOf(item.track.videoId)) }) { Icon(Icons.Rounded.DeleteOutline, "Удалить загрузку ${item.track.title}", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        },
    )
}

private class GridEntry(val id: String, val url: String?, val title: String, val subtitle: String?, val mosaic: Boolean, val onClick: () -> Unit)

/** Только desktop: сетка крупных обложек, число колонок зависит от ширины окна. */
@Composable
private fun CoverGrid(entries: List<GridEntry>) {
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        val gap = 16.dp
        val minCard = 176.dp
        val cols = ((maxWidth + gap) / (minCard + gap)).toInt().coerceAtLeast(1)
        val card = ((maxWidth - gap * (cols - 1)) / cols).coerceAtMost(260.dp)
        Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
            entries.chunked(cols).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    row.forEach { e -> CoverCard(e.url, e.id, e.title, e.subtitle, e.onClick, width = card, mosaic = e.mosaic) }
                }
            }
        }
    }
}
