package com.volna.music.ui.screens.player

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.LocalContentColor
import com.volna.music.ui.theme.DarkScheme
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import com.volna.music.ui.components.ScrollingText
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import com.volna.music.ui.components.popIn
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.volna.music.domain.model.Track
import com.volna.music.ui.components.EmptyState
import com.volna.music.ui.components.ErrorState
import com.volna.music.ui.components.SkeletonBox
import com.volna.music.ui.components.TrackRow
import com.volna.music.ui.components.rememberCoverPalette
import com.volna.music.ui.components.toBackgroundTone
import com.volna.music.ui.theme.LyricsStyle
import com.volna.music.ui.theme.SheetShape
import com.volna.music.ui.components.glass
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.text.font.FontWeight
import com.volna.music.ui.theme.volna

// ───────────── Очередь ─────────────

/** Уникальные ключи для LazyColumn: один и тот же videoId может встречаться в очереди/истории несколько раз. */
internal fun uniqueQueueKeys(prefix: String, tracks: List<Track>): List<String> {
    val seen = HashMap<String, Int>()
    return tracks.map { t ->
        val n = seen.merge(t.videoId, 1, Int::plus) ?: 1
        if (n == 1) "$prefix${t.videoId}" else "$prefix${t.videoId}#$n"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueSheet(
    ui: PlayerUi,
    onPlay: (Int) -> Unit,
    onRemove: (Int) -> Unit,
    onMove: (Int, Int) -> Unit,
    onShake: () -> Unit,
    onDismiss: () -> Unit,
) {
    com.volna.music.ui.components.AppSheet(onDismissRequest = onDismiss, skipPartiallyExpanded = true) {
        QueueSheetContent(ui, onPlay, onRemove, onMove, onShake)
    }
}

/** Содержимое шторки очереди (отдельно от окна — для скриншотных тестов). */
@Composable
fun QueueSheetContent(
    ui: PlayerUi,
    onPlay: (Int) -> Unit,
    onRemove: (Int) -> Unit,
    onMove: (Int, Int) -> Unit,
    onShake: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxHeight(0.9f).navigationBarsPadding()) {
        if (ui.isWave) WaveQueue(ui, onShake) else PlainQueue(ui, onPlay, onRemove, onMove)
    }
}

@Composable
private fun WaveQueue(ui: PlayerUi, onShake: () -> Unit) {
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("ДАЛЬШЕ", style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("Моя волна", style = MaterialTheme.typography.headlineSmall.copy(fontSize = 28.sp, fontWeight = FontWeight.ExtraBold))
                }
                Row(
                    Modifier.height(44.dp).glass(CircleShape, density = 0.5f).clickable(onClick = onShake).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Shuffle, null, Modifier.size(18.dp), tint = com.volna.music.ui.components.glassContentColor)
                    Spacer(Modifier.width(8.dp))
                    Text("Встряхнуть", style = MaterialTheme.typography.labelLarge, color = com.volna.music.ui.components.glassContentColor)
                }
            }
        }
        if (ui.wavePlayed.isNotEmpty()) {
            item { QueueHeader("История") }
            val played = ui.wavePlayed.takeLast(8)
            val playedKeys = uniqueQueueKeys("p_", played)
            itemsIndexed(played, key = { i, _ -> playedKeys.getOrElse(i) { "p_#$i" } }) { _, t ->
                Box(Modifier.graphicsLayer { alpha = 0.6f }) { TrackRow(t, onClick = {}) }
            }
        }
        ui.track?.let { t ->
            item { QueueHeader("Сейчас") }
            item { TrackRow(t, onClick = {}, isCurrent = true, isPlaying = ui.isPlaying) }
        }
        item { QueueHeader("Дальше в волне") }
        if (ui.waveUpcoming.isEmpty()) {
            item {
                Text(
                    "Волна подберёт следующие треки по ходу прослушивания",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        val upcoming = ui.waveUpcoming.take(5)
        val upcomingKeys = uniqueQueueKeys("u_", upcoming)
        itemsIndexed(upcoming, key = { i, _ -> upcomingKeys.getOrElse(i) { "u_#$i" } }) { _, t -> TrackRow(t, onClick = {}) }
    }
}

@Composable
private fun QueueHeader(text: String) {
    Text(
        text.uppercase(), style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp), color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 20.dp, end = 16.dp, top = 20.dp, bottom = 6.dp),
    )
}

/** Вид очереди: фон строки и способ перетаскивания. По умолчанию — как на телефоне; desktop: прозрачный фон и перетаскивание без долгого нажатия. */
class QueueStyle(val rowBackground: Color = Color(0xFF141418), val immediateDrag: Boolean = false)
val LocalQueueStyle = androidx.compose.runtime.staticCompositionLocalOf { QueueStyle() }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlainQueue(ui: PlayerUi, onPlay: (Int) -> Unit, onRemove: (Int) -> Unit, onMove: (Int, Int) -> Unit) {
    val queue = ui.queue
    if (queue.isEmpty()) {
        EmptyState(Icons.Rounded.Lyrics, "Очередь пуста", "Запустите трек, и он появится здесь")
        return
    }
    val rowPx = with(LocalDensity.current) { 64.dp.toPx() }
    var dragging by remember { mutableIntStateOf(-1) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val state = rememberLazyListState()
    LaunchedEffect(Unit) { state.scrollToItem((ui.currentIndex - 1).coerceIn(0, (queue.size - 1).coerceAtLeast(0))) }
    val keys = remember(queue) { uniqueQueueKeys("q_", queue) }
    val queueSize by rememberUpdatedState(queue.size)
    val immediate = LocalQueueStyle.current.immediateDrag
    Column {
        Text(
            "Очередь · ${queue.size}", style = MaterialTheme.typography.headlineSmall.copy(fontSize = 28.sp, fontWeight = FontWeight.ExtraBold),
            modifier = Modifier.padding(start = 20.dp, end = 16.dp, bottom = 8.dp),
        )
        LazyColumn(state = state, contentPadding = PaddingValues(bottom = 24.dp)) {
            itemsIndexed(queue, key = { i, _ -> keys.getOrElse(i) { "q_#$i" } }) { i, t ->
                val index by rememberUpdatedState(i)
                val swipe = rememberSwipeToDismissBoxState(
                    confirmValueChange = { v ->
                        if (v == SwipeToDismissBoxValue.EndToStart) { onRemove(index); true } else false
                    },
                )
                SwipeToDismissBox(
                    state = swipe,
                    enableDismissFromStartToEnd = false,
                    backgroundContent = {
                        // фон «удалить» рисуется только во время свайпа (иначе просвечивает под прозрачными строками desktop)
                        if (swipe.dismissDirection != SwipeToDismissBoxValue.Settled) Box(
                            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.errorContainer).padding(end = 24.dp),
                            contentAlignment = Alignment.CenterEnd,
                        ) { Icon(Icons.Rounded.DeleteOutline, "Убрать из очереди", tint = MaterialTheme.colorScheme.onErrorContainer) }
                    },
                    modifier = Modifier.height(64.dp)
                        .graphicsLayer { if (dragging == i) translationY = dragOffset },
                ) {
                    val style = LocalQueueStyle.current
                    // в светлой теме непрозрачная тёмная строка телефона заменяется на цвет шторки
                    val rowBg = if (!MaterialTheme.volna.isDark && style.rowBackground != Color.Transparent) MaterialTheme.colorScheme.surface else style.rowBackground
                    Box(Modifier.background(rowBg)) {
                        TrackRow(
                            t, onClick = { onPlay(i) },
                            isCurrent = i == ui.currentIndex, isPlaying = ui.isPlaying,
                            modifier = Modifier.height(64.dp),
                            trailing = {
                                Icon(
                                    Icons.Rounded.DragHandle, "Перетащить: ${t.title}",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 8.dp).size(28.dp).pointerInput(immediate) {
                                        val start: (androidx.compose.ui.geometry.Offset) -> Unit = { dragging = index; dragOffset = 0f }
                                        val drag: (androidx.compose.ui.input.pointer.PointerInputChange, androidx.compose.ui.geometry.Offset) -> Unit = { change, d ->
                                            change.consume()
                                            dragOffset += d.y
                                            if (dragOffset > rowPx * 0.6f && dragging < queueSize - 1) {
                                                onMove(dragging, dragging + 1); dragging += 1; dragOffset -= rowPx
                                            } else if (dragOffset < -rowPx * 0.6f && dragging > 0) {
                                                onMove(dragging, dragging - 1); dragging -= 1; dragOffset += rowPx
                                            }
                                        }
                                        val end = { dragging = -1; dragOffset = 0f }
                                        if (immediate) detectDragGestures(onDragStart = start, onDrag = drag, onDragEnd = end, onDragCancel = end)
                                        else detectDragGesturesAfterLongPress(onDragStart = start, onDrag = drag, onDragEnd = end, onDragCancel = end)
                                    },
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}

// ───────────── Текст песни ─────────────

/** Текст лежит прямо поверх клипа: без плотной подложки, буквы с мягкой тенью, края списка растворяются. */
val LocalLyricsOverClip = androidx.compose.runtime.staticCompositionLocalOf { false }

/** Подложка шторки текста на телефоне, пока под ней идёт клип. */
private val SHEET_OVER_CLIP = Color.Black.copy(alpha = 0.35f)

/** Идёт ли под плеером клип (телефон; на desktop этой доли нет). */
@Composable
internal fun rememberClipUnderPlayer(): Boolean {
    val reveal = com.volna.music.ui.components.LocalClipReveal.current
    val under by remember(reveal) { androidx.compose.runtime.derivedStateOf { reveal() > 0.5f } }
    return under
}

/** Пока открыт текст поверх клипа, плеер под ним гаснет: иначе название и кнопки мешаются со строками. */
@Composable
internal fun Modifier.underLyrics(open: Boolean): Modifier {
    val hidden by androidx.compose.animation.core.animateFloatAsState(
        if (open && rememberClipUnderPlayer()) 1f else 0f, label = "underLyrics",
    )
    return graphicsLayer { alpha = 1f - hidden }
}

/** Тень букв поверх видео; без клипа — стиль как есть. */
@Composable
private fun androidx.compose.ui.text.TextStyle.overClip(): androidx.compose.ui.text.TextStyle {
    if (!LocalLyricsOverClip.current) return this
    val blur = with(LocalDensity.current) { 6.dp.toPx() }
    return copy(shadow = androidx.compose.ui.graphics.Shadow(Color.Black, androidx.compose.ui.geometry.Offset(0f, blur / 6), blur))
}

/** Строки плавно растворяются сверху и снизу: у текста без подложки нет видимой границы. */
private fun Modifier.fadingEdges(on: Boolean): Modifier = if (!on) this else
    graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }.drawWithContent {
        drawContent()
        val edge = (56.dp.toPx() / size.height).coerceAtMost(0.3f)
        drawRect(
            Brush.verticalGradient(0f to Color.Transparent, edge to Color.Black, 1f - edge to Color.Black, 1f to Color.Transparent),
            blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
        )
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricsSheet(
    ui: PlayerUi,
    lyrics: LyricsUi,
    onSeek: (Long) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = rememberCoverPalette(ui.track?.thumbnailUrl, ui.track?.title ?: "volna")
    val bg = palette.dominant.toBackgroundTone(0.13f, 0.5f)
    val overClip = rememberClipUnderPlayer()
    val container by animateColorAsState(
        when {
            overClip -> SHEET_OVER_CLIP
            MaterialTheme.volna.black -> com.volna.music.ui.theme.sheetContainerColor
            else -> bg
        },
        label = "lyricsSheet",
    )
    com.volna.music.ui.components.AppSheet(
        onDismissRequest = onDismiss, skipPartiallyExpanded = true, containerColor = container,
        // над клипом экран позади не затемняется: видео под шторкой и над ней одинаковое
        scrimColor = if (overClip) Color.Transparent else androidx.compose.material3.BottomSheetDefaults.ScrimColor,
    ) {
        CompositionLocalProvider(LocalLyricsOverClip provides overClip) {
            // подложка шторки всегда тёмная: в светлой теме содержимому нужна тёмная схема
            // (не VolnaTheme: на Android она перекрашивает значки системных панелей)
            if (MaterialTheme.volna.isDark) LyricsSheetContent(ui, lyrics, onSeek, onRetry)
            else MaterialTheme(colorScheme = DarkScheme, typography = MaterialTheme.typography, shapes = MaterialTheme.shapes) {
                CompositionLocalProvider(LocalContentColor provides DarkScheme.onBackground) {
                    LyricsSheetContent(ui, lyrics, onSeek, onRetry)
                }
            }
        }
    }
}

/** Содержимое шторки текста (отдельно от окна — для скриншотных тестов). */
@Composable
fun LyricsSheetContent(
    ui: PlayerUi,
    lyrics: LyricsUi,
    onSeek: (Long) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val overClip = LocalLyricsOverClip.current
    run {
        Column(modifier.fillMaxHeight(0.92f).navigationBarsPadding()) {
            // поверх клипа часть отступа шапки отдана названию: его тени нужно место внутри бегущей строки
            val room = if (overClip) 8.dp else 0.dp
            Column(Modifier.padding(horizontal = 24.dp - room, vertical = if (overClip) 0.dp else 4.dp)) {
                ScrollingText(
                    ui.track?.title ?: "", style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.ExtraBold).overClip(),
                    color = MaterialTheme.volna.onMedia, bleed = PaddingValues(horizontal = room, vertical = room / 2),
                )
                Text(
                    ui.track?.artistsText ?: "", style = MaterialTheme.typography.bodyMedium.overClip(), maxLines = 1,
                    color = if (overClip) MaterialTheme.volna.onMedia else MaterialTheme.volna.onMediaVariant,
                    modifier = Modifier.padding(start = room, end = room, bottom = room / 2),
                )
            }
            // загрузка, «текста нет» и ошибка поверх видео: тёмное пятно без краёв под значком и подписями
            val message = overClip && !(lyrics is LyricsUi.Ready && lyrics.videoId.let { it == null || it == ui.track?.videoId })
            Box(
                Modifier.weight(1f).fillMaxWidth().drawBehind {
                    if (message) drawRect(Brush.radialGradient(0f to Color.Black.copy(alpha = 0.75f), 0.55f to Color.Black.copy(alpha = 0.6f), 1f to Color.Transparent, radius = size.minDimension / 2))
                },
            ) {
                when (lyrics) {
                    LyricsUi.Idle, LyricsUi.Loading -> LyricsSkeleton()
                    LyricsUi.Missing -> EmptyState(Icons.Rounded.Lyrics, "Текста нет", "Для этого трека текст песни не найден")
                    is LyricsUi.Error -> ErrorState(lyrics.message, onRetry)
                    is LyricsUi.Ready ->
                        if (lyrics.videoId != null && lyrics.videoId != ui.track?.videoId) LyricsSkeleton()
                        else key(lyrics.videoId, lyrics.lyrics.synced != null) { LyricsView(lyrics, ui.positionMs, onSeek) }
                }
            }
        }
    }
}

@Composable
private fun LyricsSkeleton() {
    Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        repeat(6) { SkeletonBox(Modifier.fillMaxWidth(if (it % 2 == 0) 0.9f else 0.65f).height(28.dp)) }
    }
}

/** Сколько после ручной прокрутки не возвращать список к текущей строке. */
internal const val LYRICS_FOLLOW_PAUSE_MS = 4_000L

@Composable
fun LyricsView(ready: LyricsUi.Ready, positionMs: Long, onSeek: (Long) -> Unit) {
    val synced = ready.lyrics.synced
    val state = rememberLazyListState()
    val overClip = LocalLyricsOverClip.current
    val lineStyle = LyricsStyle.overClip()
    if (!synced.isNullOrEmpty()) {
        val active = synced.indexOfLast { it.startMs <= positionMs } // -1: вступление, ещё не поют
        var following by remember { mutableStateOf(true) }
        val dragged by state.interactionSource.collectIsDraggedAsState()
        // колесо мыши не даёт событий перетаскивания: считаем щелчки отдельно, каждый заново отсчитывает паузу
        var wheel by remember { mutableIntStateOf(0) }
        LaunchedEffect(dragged, wheel) {
            if (dragged) {
                following = false
            } else if (!following) {
                delay(LYRICS_FOLLOW_PAUSE_MS)
                following = true
            }
        }
        LaunchedEffect(active, following) {
            if (!following) return@LaunchedEffect
            val vh = snapshotFlow { state.layoutInfo.viewportSize.height }.first { it > 0 }
            state.animateScrollToItem(active.coerceAtLeast(0), scrollOffset = -(vh / 3))
        }
        Column(Modifier.fillMaxSize()) {
            LazyColumn(
                state = state,
                modifier = Modifier.weight(1f).fillMaxWidth().testTag("lyrics_lines").fadingEdges(overClip)
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Scroll) {
                                    following = false
                                    wheel++
                                }
                            }
                        }
                    },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 48.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                itemsIndexed(synced) { i, line ->
                    val color by animateColorAsState(
                        if (i == active) Color.White else Color.White.copy(alpha = if (overClip) 0.66f else 0.45f), label = "lyric",
                    )
                    Text(
                        line.text.ifBlank { "♪" }, style = lineStyle, color = color,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                            .clickable(onClickLabel = "Перемотать к этой строке") { following = true; onSeek(line.startMs) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
            ready.lyrics.source?.let { LyricsSource(it, Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) }
        }
    } else {
        LazyColumn(state = state, contentPadding = PaddingValues(24.dp), modifier = Modifier.fadingEdges(overClip)) {
            item {
                Text(ready.lyrics.text, style = MaterialTheme.typography.titleLarge.copy(lineHeight = 30.sp).overClip(), color = Color.White.copy(alpha = 0.92f))
                ready.lyrics.source?.let { LyricsSource(it, Modifier.padding(top = 24.dp)) }
            }
        }
    }
}

@Composable
private fun LyricsSource(source: String, modifier: Modifier = Modifier) {
    Text(
        "Источник: $source", style = MaterialTheme.typography.bodySmall.overClip(),
        color = if (LocalLyricsOverClip.current) MaterialTheme.volna.onMedia else MaterialTheme.volna.onMediaVariant, modifier = modifier,
    )
}

// ───────────── Таймер сна ─────────────

@Composable
fun SleepTimerDialog(
    remainingMs: Long?,
    endOfTrack: Boolean = false,
    onStart: (Int) -> Unit,
    onEndOfTrack: () -> Unit = {},
    onCancelTimer: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        modifier = Modifier.popIn(),
        onDismissRequest = onDismiss,
        title = { Text("Таймер сна") },
        text = {
            Column {
                if (endOfTrack) {
                    Text(
                        "Музыка остановится после этого трека",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                if (remainingMs != null) {
                    Text(
                        "Музыка остановится через ${(remainingMs / 60_000) + 1} мин",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                listOf(15, 30, 45, 60, 90).forEach { m ->
                    Text(
                        "$m мин", style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.fillMaxWidth().clickable { onStart(m) }.padding(vertical = 12.dp),
                    )
                }
                Text(
                    "До конца трека", style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.fillMaxWidth().clickable { onEndOfTrack() }.padding(vertical = 12.dp),
                )
            }
        },
        confirmButton = {
            if (remainingMs != null || endOfTrack) TextButton(onClick = onCancelTimer) { Text("Выключить таймер") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
    )
}
