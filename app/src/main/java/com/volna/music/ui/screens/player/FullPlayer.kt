package com.volna.music.ui.screens.player

import com.volna.music.ui.components.ScrollingText
import androidx.compose.animation.AnimatedContent
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import com.volna.music.ui.components.PlayPauseIcon
import com.volna.music.ui.components.revealWith
import com.volna.music.ui.components.shakeOn
import com.volna.music.ui.components.stageOf
import com.volna.music.ui.theme.Motion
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
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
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
import androidx.compose.material.icons.outlined.ThumbDown as ThumbDownOutline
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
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
import com.volna.music.ui.components.LikeBurst
import com.volna.music.ui.components.LikeButton
import com.volna.music.ui.components.AuraBackground
import com.volna.music.ui.components.GlassCapsule
import com.volna.music.ui.components.LocalClipReveal
import com.volna.music.ui.components.aura
import com.volna.music.ui.components.icon
import com.volna.music.ui.components.openOutputSwitcher
import com.volna.music.domain.StreamTech
import com.volna.music.ui.components.formatDuration
import com.volna.music.ui.components.rememberCoverPalette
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
    expansion: () -> Float = { 1f },
    coverAlpha: () -> Float = { 1f },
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
            openArtist = { onCollapse(); vm.openArtists() },
        )
    }
    FullPlayerContent(ui, callbacks, modifier.underLyrics(lyricsOpen), expansion, coverAlpha)

    if (queue) {
        QueueSheet(
            ui, onPlay = vm::playQueueItem, onRemove = vm::removeFromQueue, onMove = vm::moveInQueue,
            onShake = vm::shake, onDismiss = { queue = false },
        )
    }
    if (lyricsOpen) {
        LaunchedEffect(ui.track?.videoId, ui.durationMs > 0) { vm.loadLyrics() }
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

/** Высота обложки в полноэкранном плеере; нужна и раскрытию (полёт обложки из мини-плеера). */
fun fullPlayerCoverHeight(maxWidth: androidx.compose.ui.unit.Dp, maxHeight: androidx.compose.ui.unit.Dp): androidx.compose.ui.unit.Dp =
    (maxWidth + 64.dp).coerceAtMost((maxHeight - 400.dp).coerceAtLeast(260.dp))

/**
 * Раскладка плеера без состояния — используется и в скриншотных тестах.
 * [expansion] (0..1) — степень раскрытия плеера, по ней поэтапно проявляются блоки; [coverAlpha] — прозрачность
 * обложки (пока летит «призрак» обложки из мини-плеера, настоящая скрыта). Оба читаются только в graphicsLayer.
 */
@Composable
fun FullPlayerContent(
    ui: PlayerUi,
    cb: PlayerCallbacks,
    modifier: Modifier = Modifier,
    expansion: () -> Float = { 1f },
    coverAlpha: () -> Float = { 1f },
) {
    val track = ui.track
    val palette = rememberCoverPalette(track?.thumbnailUrl, track?.title ?: "lyra")
    val auraColors = listOf(palette.dominant.aura(), palette.vibrant.aura(), palette.dominant.aura(0.26f, 0.5f))
    var heartTick by remember { mutableIntStateOf(0) }
    val context = LocalContext.current
    val clipReveal = LocalClipReveal.current
    // на телефоне обложка уступает клипу весь экран; жесты по её области (перелистывание, двойное касание) остаются
    val coverGivesWay = !com.volna.music.ui.LocalDesktopUi.current

    AuraBackground(
        auraColors,
        soft = true,
        reveal = clipReveal,
        modifier = modifier.fillMaxSize().semantics { contentDescription = "Плеер" },
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val coverH = fullPlayerCoverHeight(maxWidth, maxHeight)
            // направление последней смены трека (для анимации подписей)
            val dirHolder = remember { intArrayOf(1, ui.currentIndex) }
            if (ui.currentIndex != dirHolder[1]) {
                dirHolder[0] = if (ui.currentIndex > dirHolder[1]) 1 else -1
                dirHolder[1] = ui.currentIndex
            }
            // обложка во всю ширину, снизу растворяется в фон
            Box(
                Modifier.fillMaxWidth().height(coverH)
                    .graphicsLayer {
                        compositingStrategy = CompositingStrategy.Offscreen
                        alpha = coverAlpha() * (if (coverGivesWay) 1f - clipReveal() else 1f)
                    }
                    .drawWithContent {
                        drawContent()
                        drawRect(
                            Brush.verticalGradient(0f to Color.Black, 0.5f to Color.Black, 0.82f to Color.Black.copy(alpha = 0.45f), 1f to Color.Transparent),
                            blendMode = BlendMode.DstIn,
                        )
                    },
            ) {
                if (track == null) {
                    Cover(null, "lyra", Modifier.fillMaxSize(), RectangleShape)
                } else {
                    CoverPager(
                        ui = ui,
                        onSkipTo = cb.skipTo, onNext = cb.next,
                        onDoubleTap = { if (ui.like != LikeStatus.LIKE) cb.like(); heartTick++ },
                    )
                }
            }
            if (track != null) LikeBurst(heartTick, Modifier.align(Alignment.TopCenter).padding(top = coverH / 2 - 48.dp))
            // «хват»
            Box(
                Modifier.align(Alignment.TopCenter).graphicsLayer { alpha = stageOf(expansion(), 0.6f, 1f) }.statusBarsPadding().padding(top = 10.dp)
                    .size(width = 44.dp, height = 5.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.45f))
                    .clickable(onClick = cb.collapse).semantics { contentDescription = "Свернуть плеер" },
            )

            Column(Modifier.fillMaxSize().navigationBarsPadding()) {
                Spacer(Modifier.height(coverH - 44.dp))
                Box(Modifier.revealWith(expansion, 0.50f, 0.85f)) { TrackInfo(ui, cb, dirHolder[0]) }
                Spacer(Modifier.height(14.dp))
                Column(Modifier.padding(horizontal = 24.dp).revealWith(expansion, 0.56f, 0.90f)) {
                    SeekBar(ui.positionMs, ui.durationMs, ui.bufferedMs, cb.seekTo)
                    TimeRow(ui)
                }
                Spacer(Modifier.weight(1f))
                Box(Modifier.revealWith(expansion, 0.62f, 0.95f)) { Transport(ui, cb) }
                Spacer(Modifier.weight(1f))
                Box(Modifier.revealWith(expansion, 0.70f, 1f)) { BottomActions(ui, cb, onOutput = { openOutputSwitcher(context) }) }
                Spacer(Modifier.height(10.dp))
            }
        }
    }
}

@Composable
private fun TimeRow(ui: PlayerUi) {
    val c = MaterialTheme.volna
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(formatDuration(ui.positionMs), style = TimeStyle.copy(fontSize = 13.sp), color = c.onMediaVariant, modifier = Modifier.weight(1f))
            Text(
                "\u2212" + formatDuration((ui.durationMs - ui.positionMs).coerceAtLeast(0)),
                style = TimeStyle.copy(fontSize = 13.sp), color = c.onMediaVariant,
                modifier = Modifier.weight(1f), textAlign = TextAlign.End,
            )
        }
        val tech = ui.streamTech?.sourceLabel(ui.fromDownload)
        if (tech != null) {
            Text(
                tech, style = TimeStyle.copy(fontSize = 12.sp), color = c.onMediaVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
            )
        }
    }
}

/** Подпись устройства вывода: «Bluetooth: HOCO W35», «USB: …», «Проводные наушники», «Динамик телефона». */
fun com.volna.music.domain.AudioOutput?.outputLabel(): String = when (this?.kind) {
    null -> "Динамик телефона"
    com.volna.music.domain.AudioOutputKind.BLUETOOTH -> "Bluetooth: $name"
    com.volna.music.domain.AudioOutputKind.USB -> "USB: $name"
    else -> name
}

/** «opus · 160 кбит/с · 48 кГц»; неизвестные части пропускаются. */
fun StreamTech.label(): String? {
    val parts = listOfNotNull(
        codec,
        bitrateKbps?.let { "$it кбит/с" },
        sampleRateHz?.let { hz -> if (hz % 1000 == 0) "${hz / 1000} кГц" else "${"%.1f".format(java.util.Locale.US, hz / 1000f).replace('.', ',')} кГц" },
    )
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

/** «opus · 160 кбит/с · 48 кГц» / «Из загрузок: …» (формат потока, это не Bluetooth-кодек). */
fun StreamTech.sourceLabel(fromDownload: Boolean): String? =
    label()?.let { if (fromDownload) "Из загрузок: $it" else it }

@Composable
internal fun CoverPager(
    ui: PlayerUi,
    onSkipTo: (Int) -> Unit, onNext: () -> Unit, onDoubleTap: () -> Unit,
    onPagerState: (androidx.compose.foundation.pager.PagerState) -> Unit = {},
) {
    val queue = ui.queue
    val extra = if (ui.isWave && queue.isNotEmpty()) 1 else 0
    val pageCount = queue.size.coerceAtLeast(1) + extra
    val index = ui.currentIndex.coerceIn(0, pageCount - 1)
    val pager = rememberPagerState(initialPage = index) { pageCount }
    androidx.compose.runtime.SideEffect { onPagerState(pager) }
    // ключи страниц — по videoId (с номером вхождения на случай дублей), а не по индексу
    val pageKeys = remember(queue) {
        val seen = HashMap<String, Int>()
        queue.map { t -> "${t.videoId}#${seen.merge(t.videoId, 1, Int::plus)}" }
    }
    // Идентичность текущей страницы: волна обрезает историю спереди, поэтому при смене трека индекс и размер очереди
    // могут не измениться (а LazyLayout сам «приклеивает» pager к ключу старой страницы). Синхронизируем по ключу.
    val currentKey by rememberUpdatedState(pageKeys.getOrNull(index) ?: "extra#$index")
    val currentIndex by rememberUpdatedState(index)
    val currentPageCount by rememberUpdatedState(pageCount)
    val currentQueueSize by rememberUpdatedState(queue.size)
    val currentKeys by rememberUpdatedState(pageKeys)
    // true, пока прокрутку начал палец пользователя (а не программная синхронизация с очередью)
    val userDrag = remember { booleanArrayOf(false) }

    LaunchedEffect(pager) {
        pager.interactionSource.interactions.collect { if (it is androidx.compose.foundation.interaction.DragInteraction.Start) userDrag[0] = true }
    }
    // Программная синхронизация: страница всегда доводится до целой и соответствует текущему треку. Любое изменение
    // ключа трека, индекса или размера очереди (волна дописывает/обрезает очередь прямо во время анимации)
    // перезапускает довод от текущего дробного положения.
    LaunchedEffect(pager) {
        var shownKey: String? = null
        snapshotFlow { Triple(currentKey, currentIndex, currentPageCount) }.collectLatest { (key, target, _) ->
            if (userDrag[0] && pager.isScrollInProgress) return@collectLatest // палец ведёт — не мешаем
            // страница, которую показывали, исчезла из очереди (очередь заменена целиком) — без «пролистывания» чужих обложек
            val replaced = shownKey != null && shownKey !in currentKeys
            shownKey = key
            if (replaced) {
                withContext(NonCancellable) { pager.scrollToPage(target) }
                return@collectLatest
            }
            if (pager.currentPage != target || pager.currentPageOffsetFraction != 0f) pager.animateScrollToPage(target)
            if (pager.currentPage != target || pager.currentPageOffsetFraction != 0f) {
                withContext(NonCancellable) { pager.scrollToPage(target) }
            }
        }
    }
    // Смена трека — только по жесту пользователя: реагируем на остановку прокрутки, начатой пальцем.
    LaunchedEffect(pager) {
        snapshotFlow { pager.isScrollInProgress }.collect { scrolling ->
            if (!scrolling && userDrag[0]) {
                userDrag[0] = false
                val p = pager.currentPage
                if (p != currentIndex && currentQueueSize > 0) {
                    if (p >= currentQueueSize) onNext() else onSkipTo(p)
                }
            }
        }
    }
    HorizontalPager(
        state = pager,
        beyondViewportPageCount = 1,
        key = { page -> pageKeys.getOrNull(page) ?: "extra#$page" },
        modifier = Modifier.fillMaxSize(),
    ) { page ->
        val t = queue.getOrNull(page) ?: ui.track?.takeIf { queue.isEmpty() }
        val offset = ((pager.currentPage - page) + pager.currentPageOffsetFraction).absoluteValue.coerceIn(0f, 1f)
        Box(
            Modifier.fillMaxSize()
                .graphicsLayer {
                    // соседние обложки чуть меньше и прозрачнее — «карусель»
                    alpha = 1f - 0.55f * offset
                    val sc = 1f - 0.06f * offset
                    scaleX = sc; scaleY = sc
                }
                .pointerInput(Unit) { detectTapGestures(onDoubleTap = { onDoubleTap() }) },
            contentAlignment = Alignment.Center,
        ) {
            if (t != null) {
                Crossfade(t.thumbnailUrl to t.title, animationSpec = tween(300), label = "cover") { (url, title) ->
                    Cover(url, title, Modifier.fillMaxSize(), RectangleShape, contentDescription = "Обложка: $title. Дважды нажмите, чтобы отметить")
                }
            } else {
                Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.06f)), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Color.White, strokeWidth = 3.dp)
                }
            }
        }
    }
}

/** Подпись трека: новая «приезжает» со стороны смены (вперёд — справа), старая уезжает в противоположную. */
private fun trackTextTransition(direction: Int): ContentTransform =
    (fadeIn(tween(Motion.Medium, delayMillis = 60, easing = Motion.Decelerate)) +
        slideInHorizontally(tween(Motion.Medium, easing = Motion.Emphasized)) { (it / 5) * direction }) togetherWith
        (fadeOut(tween(Motion.Fast)) + slideOutHorizontally(tween(Motion.Medium, easing = Motion.Emphasized)) { -(it / 6) * direction })

@Composable
private fun TrackInfo(ui: PlayerUi, cb: PlayerCallbacks, direction: Int = 1) {
    val c = MaterialTheme.volna
    val t = ui.track
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                ui.source.label().uppercase(), style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp),
                color = c.onMediaVariant, maxLines = 1,
            )
            Spacer(Modifier.height(2.dp))
            AnimatedContent(
                targetState = t?.title ?: "Ничего не играет",
                transitionSpec = { trackTextTransition(direction) }, label = "title",
            ) { title ->
                ScrollingText(
                    title, style = MaterialTheme.typography.headlineMedium.copy(fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.ExtraBold),
                    color = c.onMedia,
                )
            }
            AnimatedContent(
                targetState = t?.artistsDisplay?.ifBlank { null } ?: if (t?.isVideo == true) "Видео YouTube" else " ",
                transitionSpec = { trackTextTransition(direction) }, label = "artist",
            ) { artist ->
                ScrollingText(
                    artist,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                    color = c.onMediaVariant,
                    modifier = Modifier.clickable(enabled = t?.artists?.any { it.id != null } == true, onClick = cb.openArtist),
                )
            }
        }
        LikeButton(
            liked = ui.like == LikeStatus.LIKE, onClick = cb.like, size = 48.dp, iconSize = 28.dp, idleTint = c.onMedia,
        )
        IconButton(onClick = cb.openMenu, Modifier.size(48.dp)) {
            Icon(Icons.Rounded.MoreVert, "Меню трека", tint = c.onMedia)
        }
    }
}

@Composable
private fun Transport(ui: PlayerUi, cb: PlayerCallbacks) {
    val c = MaterialTheme.volna
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
    ) {
        if (ui.isWave) {
            val dislikeTint by animateColorAsState(
                if (ui.like == LikeStatus.DISLIKE) MaterialTheme.colorScheme.error else c.onMediaVariant, tween(Motion.Short), label = "dislikeTint",
            )
            IconButton(onClick = cb.dislike, Modifier.size(48.dp).shakeOn(ui.like == LikeStatus.DISLIKE), enabled = ui.track != null) {
                Icon(
                    if (ui.like == LikeStatus.DISLIKE) Icons.Rounded.ThumbDown else Icons.Outlined.ThumbDownOutline,
                    "Не нравится", Modifier.size(26.dp), tint = dislikeTint,
                )
            }
        } else {
            IconButton(onClick = cb.shuffle, Modifier.size(48.dp)) {
                Icon(Icons.Rounded.Shuffle, if (ui.shuffle) "Перемешивание включено" else "Перемешать", tint = if (ui.shuffle) MaterialTheme.colorScheme.primary else c.onMediaVariant)
            }
        }
        IconButton(onClick = cb.previous, Modifier.size(64.dp)) { Icon(Icons.Rounded.SkipPrevious, "Предыдущий трек", Modifier.size(48.dp), tint = c.onMedia) }
        Box(
            Modifier.size(84.dp).clip(CircleShape)
                .semantics { contentDescription = if (ui.isPlaying) "Пауза" else "Играть" }
                .clickable(onClick = cb.playPause),
            contentAlignment = Alignment.Center,
        ) {
            if (ui.isBuffering && !ui.isPlaying) {
                CircularProgressIndicator(Modifier.size(40.dp), color = Color.White, strokeWidth = 3.dp)
            } else {
                PlayPauseIcon(ui.isPlaying, Color.White, size = 76.dp)
            }
        }
        IconButton(onClick = cb.next, Modifier.size(64.dp)) { Icon(Icons.Rounded.SkipNext, "Следующий трек", Modifier.size(48.dp), tint = c.onMedia) }
        if (ui.isWave) {
            IconButton(onClick = cb.openWaveSettings, Modifier.size(48.dp)) { Icon(Icons.Rounded.Tune, "Настроить волну", tint = c.onMediaVariant) }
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

/** Нижний ряд: «Текст» · стеклянная капсула (вывод, скачать, таймер сна) · «Очередь»; под капсулой — имя устройства. */
@Composable
private fun BottomActions(ui: PlayerUi, cb: PlayerCallbacks, onOutput: () -> Unit) {
    val c = MaterialTheme.volna
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                IconButton(onClick = cb.openLyrics, Modifier.size(52.dp)) { Icon(Icons.Rounded.Lyrics, "Текст песни", Modifier.size(26.dp), tint = c.onMediaVariant) }
            }
            GlassCapsule(Modifier.height(56.dp), density = 0.55f, onMedia = true) {
                CapsuleButton(onOutput, "Устройство вывода: ${ui.audioOutput?.name ?: "динамик"}") {
                    Icon(ui.audioOutput.icon, null, Modifier.size(24.dp), tint = c.onMedia)
                }
                CapsuleDivider()
                CapsuleButton(cb.download, if (ui.downloadStatus == DownloadStatus.DONE) "Скачано" else "Скачать", enabled = ui.track != null && ui.downloadStatus != DownloadStatus.DONE) {
                    when (ui.downloadStatus) {
                        DownloadStatus.DONE -> Icon(Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
                        DownloadStatus.DOWNLOADING -> CircularProgressIndicator(
                            progress = { ui.downloadProgress.coerceIn(0.03f, 1f) }, modifier = Modifier.size(24.dp), color = c.onMedia, strokeWidth = 2.dp,
                        )
                        else -> Icon(Icons.Rounded.Download, null, tint = c.onMedia)
                    }
                }
                CapsuleDivider()
                CapsuleButton(cb.openSleep, if (ui.sleepRemainingMs != null || ui.sleepEndOfTrack) "Таймер сна включён" else "Таймер сна") {
                    val sleepOn = ui.sleepRemainingMs != null || ui.sleepEndOfTrack
                    Icon(if (sleepOn) Icons.Rounded.Bedtime else Icons.Outlined.Bedtime, null, tint = if (sleepOn) MaterialTheme.colorScheme.primary else c.onMedia)
                }
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                IconButton(onClick = cb.openQueue, Modifier.size(52.dp)) { Icon(Icons.Rounded.QueueMusic, "Очередь", Modifier.size(26.dp), tint = c.onMediaVariant) }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            ui.audioOutput.outputLabel(), style = MaterialTheme.typography.bodySmall, color = c.onMediaVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.clip(CircleShape).clickable(onClick = onOutput).padding(horizontal = 12.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun CapsuleButton(onClick: () -> Unit, description: String, enabled: Boolean = true, content: @Composable () -> Unit) {
    Box(
        Modifier.width(64.dp).fillMaxHeight().clickable(enabled = enabled, onClick = onClick).semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun CapsuleDivider() {
    Box(Modifier.width(1.dp).height(28.dp).background(Color.White.copy(alpha = 0.16f)))
}
