package com.volna.music.ui.screens.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.volna.music.domain.QueueSource
import com.volna.music.domain.RepeatMode
import com.volna.music.domain.DownloadStatus
import com.volna.music.domain.model.LikeStatus
import com.volna.music.ui.components.Cover
import com.volna.music.ui.components.HeartBurst
import com.volna.music.ui.components.LikeButton
import com.volna.music.ui.components.WaveBackground
import com.volna.music.ui.components.formatDuration
import com.volna.music.ui.components.rememberCoverPalette
import com.volna.music.ui.components.toBackgroundTone
import com.volna.music.ui.navigation.Route
import com.volna.music.ui.screens.home.WaveSettingsSheet
import com.volna.music.ui.screens.home.WaveViewModel
import com.volna.music.ui.theme.TimeStyle
import com.volna.music.ui.theme.volna
import kotlin.math.absoluteValue

@Stable
class PlayerCallbacks(
    val collapse: () -> Unit = {},
    val playPause: () -> Unit = {},
    val next: () -> Unit = {},
    val previous: () -> Unit = {},
    val seekTo: (Long) -> Unit = {},
    val like: () -> Unit = {},
    val dislike: () -> Unit = {},
    val shuffle: () -> Unit = {},
    val repeat: () -> Unit = {},
    val skipTo: (Int) -> Unit = {},
    val openQueue: () -> Unit = {},
    val openLyrics: () -> Unit = {},
    val openMenu: () -> Unit = {},
    val openSleep: () -> Unit = {},
    val openWaveSettings: () -> Unit = {},
    val download: () -> Unit = {},
    val openArtist: () -> Unit = {},
)

fun QueueSource?.label(): String = when (this) {
    is QueueSource.Wave -> when (val s = seed) {
        is com.volna.music.domain.WaveSeed.MyWave -> "Моя волна"
        is com.volna.music.domain.WaveSeed.ByTrack -> "Волна по треку"
        is com.volna.music.domain.WaveSeed.ByArtist -> "Волна: ${s.name}"
        is com.volna.music.domain.WaveSeed.ByAlbum -> "Волна по альбому"
        is com.volna.music.domain.WaveSeed.ByPlaylist -> "Волна по плейлисту"
    }
    is QueueSource.Album -> "Из альбома"
    is QueueSource.Playlist -> "Из плейлиста"
    QueueSource.Liked -> "Мне нравится"
    QueueSource.Downloads -> "Скачанное"
    QueueSource.Search -> "Из поиска"
    QueueSource.Other, null -> "Сейчас играет"
}

/** Полноэкранный плеер со ViewModel и шторками. */
@Composable
fun FullPlayer(
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier,
    vm: PlayerViewModel = hiltViewModel(),
    waveVm: WaveViewModel = hiltViewModel(),
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val lyrics by vm.lyrics.collectAsStateWithLifecycle()
    val wave by waveVm.ui.collectAsStateWithLifecycle()
    var queue by remember { mutableStateOf(false) }
    var lyricsOpen by remember { mutableStateOf(false) }
    var sleep by remember { mutableStateOf(false) }
    var waveSheet by remember { mutableStateOf(false) }

    val callbacks = remember(vm, waveVm) {
        PlayerCallbacks(
            collapse = onCollapse, playPause = vm::playPause, next = vm::next, previous = vm::previous,
            seekTo = vm::seekTo, like = vm::toggleLike, dislike = vm::dislike, shuffle = vm::toggleShuffle,
            repeat = vm::cycleRepeat, skipTo = vm::skipToIndex,
            openQueue = { queue = true }, openLyrics = { lyricsOpen = true }, openMenu = vm::showMenu,
            openSleep = { sleep = true }, openWaveSettings = { waveSheet = true }, download = vm::download,
            openArtist = { vm.openArtist()?.let { r -> onCollapse(); vm.navigate(r) } },
        )
    }
    FullPlayerContent(ui, callbacks, modifier)

    if (queue) {
        QueueSheet(
            ui, onPlay = vm::playQueueItem, onRemove = vm::removeFromQueue, onMove = vm::moveInQueue,
            onShake = vm::shake, onDismiss = { queue = false },
        )
    }
    if (lyricsOpen) {
        LaunchedEffect(ui.track?.videoId) { vm.loadLyrics() }
        LyricsSheet(ui, lyrics, onSeek = vm::seekTo, onRetry = { vm.loadLyrics(force = true) }, onDismiss = { lyricsOpen = false })
    }
    if (sleep) {
        SleepTimerDialog(
            remainingMs = ui.sleepRemainingMs,
            endOfTrack = ui.sleepEndOfTrack,
            onStart = { vm.startSleep(it); sleep = false },
            onEndOfTrack = { vm.startSleepEndOfTrack(); sleep = false },
            onCancelTimer = { vm.cancelSleep(); sleep = false },
            onDismiss = { sleep = false },
        )
    }
    if (waveSheet) {
        WaveSettingsSheet(
            settings = wave.settings, onChange = waveVm::update, onReset = waveVm::reset,
            onApply = { waveVm.applyAndListen(); waveSheet = false }, onDismiss = { waveSheet = false },
        )
    }
}

/** Раскладка плеера без состояния — используется и в скриншотных тестах. */
@Composable
fun FullPlayerContent(
    ui: PlayerUi,
    cb: PlayerCallbacks,
    modifier: Modifier = Modifier,
) {
    val track = ui.track
    val palette = rememberCoverPalette(track?.thumbnailUrl, track?.title ?: "volna")
    val top = palette.dominant.toBackgroundTone(0.22f, 0.6f)
    val bottom = palette.vibrant.toBackgroundTone(0.1f, 0.5f)
    val colors = MaterialTheme.volna
    var heartTick by remember { mutableIntStateOf(0) }

    Box(
        modifier.fillMaxSize()
            .background(Brush.verticalGradient(listOf(top, bottom, Color(0xFF080A0F))))
            .semantics { contentDescription = "Плеер" },
    ) {
        if (ui.isWave) {
            WaveBackground(
                Modifier.fillMaxSize().graphicsLayer { alpha = 0.32f },
                c1 = palette.vibrant.toBackgroundTone(0.55f, 0.8f), c2 = colors.waveMid, c3 = colors.waveEnd,
                level = if (ui.isPlaying) 0.55f else 0.2f,
                base = Color.Transparent,
            )
        }
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            PlayerHeader(ui, cb)
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                val cover = minOf(maxWidth - 48.dp, maxHeight - 8.dp).coerceAtLeast(120.dp)
                if (track == null) {
                    Cover(null, "volna", Modifier.size(cover), RoundedCornerShape(24.dp))
                } else {
                    CoverPager(
                        ui = ui, cover = cover, glow = palette.dominant,
                        onSkipTo = cb.skipTo, onNext = cb.next,
                        onDoubleTap = { if (ui.like != LikeStatus.LIKE) cb.like(); heartTick++ },
                    )
                    HeartBurst(heartTick, Modifier.align(Alignment.Center))
                }
            }
            Spacer(Modifier.height(16.dp))
            TrackInfo(ui, cb)
            Column(Modifier.padding(horizontal = 24.dp)) {
                SeekBar(ui.positionMs, ui.durationMs, ui.bufferedMs, cb.seekTo)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(formatDuration(ui.positionMs), style = TimeStyle, color = colors.onMediaVariant)
                    Text(formatDuration(ui.durationMs), style = TimeStyle, color = colors.onMediaVariant)
                }
            }
            Transport(ui, cb)
            BottomActions(ui, cb)
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun PlayerHeader(ui: PlayerUi, cb: PlayerCallbacks) {
    val c = MaterialTheme.volna
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = cb.collapse) {
            Icon(Icons.Rounded.KeyboardArrowDown, "Свернуть плеер", Modifier.size(32.dp), tint = c.onMedia)
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("ИГРАЕТ ИЗ", style = MaterialTheme.typography.labelSmall, color = c.onMediaVariant)
            Text(
                ui.source.label(), style = MaterialTheme.typography.titleSmall, color = c.onMedia,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (ui.isWave) {
            IconButton(onClick = cb.openWaveSettings) { Icon(Icons.Rounded.Tune, "Настроить волну", tint = c.onMedia) }
        }
        IconButton(onClick = cb.openMenu) { Icon(Icons.Rounded.MoreVert, "Меню трека", tint = c.onMedia) }
    }
}

@Composable
private fun CoverPager(
    ui: PlayerUi, cover: Dp, glow: Color,
    onSkipTo: (Int) -> Unit, onNext: () -> Unit, onDoubleTap: () -> Unit,
) {
    val queue = ui.queue
    val extra = if (ui.isWave && queue.isNotEmpty()) 1 else 0
    val pageCount = queue.size.coerceAtLeast(1) + extra
    val index = ui.currentIndex.coerceIn(0, pageCount - 1)
    val pager = rememberPagerState(initialPage = index) { pageCount }
    val currentIndex by rememberUpdatedState(index)
    val currentQueueSize by rememberUpdatedState(queue.size)

    LaunchedEffect(index, pageCount) {
        if (pager.currentPage != index) pager.animateScrollToPage(index)
    }
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.collect { p ->
            if (p != currentIndex && currentQueueSize > 0) {
                if (p >= currentQueueSize) onNext() else onSkipTo(p)
            }
        }
    }
    val sidePadding = ((androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp - cover) / 2).coerceAtLeast(0.dp)
    Box(
        Modifier.fillMaxWidth().height(cover).drawBehind {
            val r = size.height * 0.62f
            drawCircle(
                Brush.radialGradient(listOf(glow.copy(alpha = 0.35f), Color.Transparent), center = Offset(size.width / 2, size.height / 2 + 16.dp.toPx()), radius = r),
                radius = r, center = Offset(size.width / 2, size.height / 2 + 16.dp.toPx()),
            )
        },
    ) {
        HorizontalPager(
            state = pager,
            pageSize = PageSize.Fixed(cover),
            contentPadding = PaddingValues(horizontal = sidePadding),
            pageSpacing = 16.dp,
            beyondViewportPageCount = 1,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            val t = queue.getOrNull(page) ?: ui.track?.takeIf { queue.isEmpty() }
            val offset = ((pager.currentPage - page) + pager.currentPageOffsetFraction).absoluteValue.coerceIn(0f, 1f)
            Box(
                Modifier.size(cover)
                    .graphicsLayer {
                        val s = 1f - 0.1f * offset
                        scaleX = s; scaleY = s; alpha = 1f - 0.35f * offset
                    }
                    .pointerInput(Unit) { detectTapGestures(onDoubleTap = { onDoubleTap() }) },
                contentAlignment = Alignment.Center,
            ) {
                if (t != null) {
                    Crossfade(t.thumbnailUrl to t.title, animationSpec = tween(300), label = "cover") { (url, title) ->
                        Cover(url, title, Modifier.size(cover), RoundedCornerShape(24.dp), contentDescription = "Обложка: $title. Дважды нажмите, чтобы отметить")
                    }
                } else {
                    Box(
                        Modifier.size(cover).clip(RoundedCornerShape(24.dp)).background(Color.White.copy(alpha = 0.08f)),
                        contentAlignment = Alignment.Center,
                    ) { CircularProgressIndicator(color = Color.White, strokeWidth = 3.dp) }
                }
            }
        }
    }
}

@Composable
private fun TrackInfo(ui: PlayerUi, cb: PlayerCallbacks) {
    val c = MaterialTheme.volna
    val t = ui.track
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            AnimatedContent(
                targetState = t?.title ?: "Ничего не играет",
                transitionSpec = { fadeIn(tween(300)) togetherWith fadeOut(tween(200)) }, label = "title",
            ) { title ->
                Text(
                    title, style = MaterialTheme.typography.headlineSmall.copy(fontSize = 22.sp, lineHeight = 28.sp),
                    color = c.onMedia, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                t?.artistsText?.ifBlank { null } ?: if (t?.isVideo == true) "Видео YouTube" else " ",
                style = MaterialTheme.typography.bodyLarge, color = c.onMediaVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clickable(enabled = t?.artists?.any { it.id != null } == true, onClick = cb.openArtist),
            )
        }
        IconButton(onClick = cb.dislike, enabled = t != null) {
            Icon(
                Icons.Rounded.ThumbDown, "Не нравится",
                tint = if (ui.like == LikeStatus.DISLIKE) MaterialTheme.colorScheme.error else c.onMediaVariant,
            )
        }
        LikeButton(
            liked = ui.like == LikeStatus.LIKE, onClick = cb.like, size = 48.dp, iconSize = 30.dp, idleTint = c.onMedia,
        )
    }
}

@Composable
private fun Transport(ui: PlayerUi, cb: PlayerCallbacks) {
    val c = MaterialTheme.volna
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
    ) {
        if (ui.isWave) {
            IconButton(onClick = cb.openWaveSettings, Modifier.size(48.dp)) { Icon(Icons.Rounded.Tune, "Настроить волну", tint = c.onMedia) }
        } else {
            IconButton(onClick = cb.shuffle, Modifier.size(48.dp)) {
                Icon(Icons.Rounded.Shuffle, if (ui.shuffle) "Перемешивание включено" else "Перемешать", tint = if (ui.shuffle) MaterialTheme.colorScheme.primary else c.onMediaVariant)
            }
        }
        IconButton(onClick = cb.previous, Modifier.size(56.dp)) { Icon(Icons.Rounded.SkipPrevious, "Предыдущий трек", Modifier.size(40.dp), tint = c.onMedia) }
        Box(
            Modifier.size(72.dp).clip(CircleShape).background(Color.White)
                .semantics { contentDescription = if (ui.isPlaying) "Пауза" else "Играть" }
                .clickable(onClick = cb.playPause),
            contentAlignment = Alignment.Center,
        ) {
            if (ui.isBuffering && !ui.isPlaying) {
                CircularProgressIndicator(Modifier.size(32.dp), color = Color(0xFF04201B), strokeWidth = 3.dp)
            } else {
                Icon(if (ui.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, Modifier.size(40.dp), tint = Color(0xFF04201B))
            }
        }
        IconButton(onClick = cb.next, Modifier.size(56.dp)) { Icon(Icons.Rounded.SkipNext, "Следующий трек", Modifier.size(40.dp), tint = c.onMedia) }
        if (ui.isWave) {
            IconButton(onClick = cb.openQueue, Modifier.size(48.dp)) { Icon(Icons.Rounded.History, "История волны", tint = c.onMedia) }
        } else {
            IconButton(onClick = cb.repeat, Modifier.size(48.dp)) {
                Icon(
                    if (ui.repeat == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                    when (ui.repeat) { RepeatMode.OFF -> "Повтор выключен"; RepeatMode.ALL -> "Повторять всё"; RepeatMode.ONE -> "Повторять трек" },
                    tint = if (ui.repeat != RepeatMode.OFF) MaterialTheme.colorScheme.primary else c.onMediaVariant,
                )
            }
        }
    }
}

@Composable
private fun BottomActions(ui: PlayerUi, cb: PlayerCallbacks) {
    val c = MaterialTheme.volna
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = cb.openQueue) { Icon(Icons.Rounded.QueueMusic, "Очередь", tint = c.onMedia) }
        IconButton(onClick = cb.openLyrics) { Icon(Icons.Rounded.Lyrics, "Текст песни", tint = c.onMedia) }
        IconButton(onClick = cb.download, enabled = ui.track != null && ui.downloadStatus != DownloadStatus.DONE) {
            when (ui.downloadStatus) {
                DownloadStatus.DONE -> Icon(Icons.Rounded.CheckCircle, "Скачано", tint = MaterialTheme.colorScheme.primary)
                DownloadStatus.DOWNLOADING -> CircularProgressIndicator(
                    progress = { ui.downloadProgress.coerceIn(0.03f, 1f) }, modifier = Modifier.size(24.dp), color = c.onMedia, strokeWidth = 2.dp,
                )
                else -> Icon(Icons.Rounded.Download, "Скачать", tint = c.onMedia)
            }
        }
        IconButton(onClick = cb.openSleep) {
            Icon(
                Icons.Rounded.Bedtime, if (ui.sleepRemainingMs != null || ui.sleepEndOfTrack) "Таймер сна включён" else "Таймер сна",
                tint = if (ui.sleepRemainingMs != null || ui.sleepEndOfTrack) MaterialTheme.colorScheme.primary else c.onMedia,
            )
        }
    }
}
