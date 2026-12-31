package com.volna.music.ui.screens.player

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.volna.music.domain.AudioOutput
import com.volna.music.domain.DownloadRepository
import com.volna.music.domain.StreamTech
import com.volna.music.domain.DownloadStatus
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.PlayerController
import com.volna.music.domain.QueueSource
import com.volna.music.domain.RepeatMode
import com.volna.music.domain.WaveEngine
import com.volna.music.domain.WaveSeed
import com.volna.music.domain.differentDuration
import com.volna.music.domain.model.LikeStatus
import com.volna.music.domain.model.Lyrics
import com.volna.music.domain.model.Track
import com.volna.music.player.SleepTimer
import com.volna.music.player.SleepTimerState
import com.volna.music.ui.navigation.Route
import com.volna.music.ui.navigation.UiCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@Immutable
data class PlayerUi(
    val track: Track? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0,
    val bufferedMs: Long = 0,
    val durationMs: Long = 0,
    val queue: List<Track> = emptyList(),
    val currentIndex: Int = -1,
    val repeat: RepeatMode = RepeatMode.OFF,
    val shuffle: Boolean = false,
    val source: QueueSource? = null,
    val like: LikeStatus = LikeStatus.NONE,
    val isWave: Boolean = false,
    val waveUpcoming: List<Track> = emptyList(),
    val wavePlayed: List<Track> = emptyList(),
    val offline: Boolean = false,
    val error: String? = null,
    val downloadStatus: DownloadStatus? = null,
    val downloadProgress: Float = 0f,
    val sleepRemainingMs: Long? = null,
    val sleepEndOfTrack: Boolean = false,
    val streamTech: StreamTech? = null,
    /** Играет скачанный файл (а не поток с YouTube) — для подписи источника звука. */
    val fromDownload: Boolean = false,
    val audioOutput: AudioOutput? = null,
) {
    val hasTrack: Boolean get() = track != null
    val progress: Float get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
}

@Immutable
sealed interface LyricsUi {
    data object Idle : LyricsUi
    data object Loading : LyricsUi
    data object Missing : LyricsUi
    data class Error(val message: String) : LyricsUi
    /** [videoId] — чей это текст: чужой не показываем, пока грузится новый. */
    data class Ready(val lyrics: Lyrics, val videoId: String? = null) : LyricsUi
}

@HiltViewModel
class PlayerViewModel @Inject constructor(
    private val player: PlayerController,
    private val wave: WaveEngine,
    private val music: MusicRepository,
    downloads: DownloadRepository,
    private val coordinator: UiCoordinator,
    private val sleepTimer: SleepTimer,
) : ViewModel() {

    val ui: StateFlow<PlayerUi> = combine(
        player.state, wave.state, coordinator.likes, downloads.downloads, sleepTimer.state,
    ) { p, w, likes, dl, sleep ->
        val t = p.current
        val item = t?.let { cur -> dl.firstOrNull { it.track.videoId == cur.videoId } }
        PlayerUi(
            track = t, isPlaying = p.isPlaying, isBuffering = p.isBuffering,
            positionMs = p.positionMs, bufferedMs = p.bufferedMs, durationMs = p.durationMs,
            queue = p.queue, currentIndex = p.currentIndex, repeat = p.repeat, shuffle = p.shuffle,
            source = p.source,
            like = t?.let { coordinator.effectiveLike(it, likes) } ?: LikeStatus.NONE,
            isWave = p.source is QueueSource.Wave,
            waveUpcoming = if (p.source is QueueSource.Wave) w.upcoming else emptyList(),
            wavePlayed = if (p.source is QueueSource.Wave) w.played else emptyList(),
            offline = p.isOffline || w.offline, error = p.error,
            downloadStatus = item?.status, downloadProgress = item?.progress ?: 0f,
            sleepRemainingMs = (sleep as? SleepTimerState.Countdown)?.remainingMs,
            sleepEndOfTrack = sleep is SleepTimerState.EndOfTrack,
            streamTech = p.streamTech, fromDownload = p.isOffline, audioOutput = p.audioOutput,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PlayerUi())

    /** Есть ли текущий трек (для показа мини-плеера без обновлений каждые 500 мс). */
    val hasTrack: StateFlow<Boolean> = player.state.map { it.current != null }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), player.state.value.current != null)

    /** Текущий трек (обновляется только при смене трека) — для цветов фона приложения. */
    val currentTrack: StateFlow<Track?> = player.state.map { it.current }
        .distinctUntilChanged { a, b -> a?.videoId == b?.videoId }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), player.state.value.current)

    private val _lyrics = MutableStateFlow<LyricsUi>(LyricsUi.Idle)
    val lyrics: StateFlow<LyricsUi> = _lyrics
    private var lyricsFor: String? = null
    private var lyricsJob: Job? = null
    /** Тайминги не удалось узнать из-за временного сбоя: при следующем открытии спросить снова. */
    private var lyricsRetry = false
    private var lyricsVideoId: String? = null
    private var lyricsDurationMs = 0L

    init {
        // поток оказался другой длины, чем обещали метаданные: текст, подобранный по прежней, не годится
        viewModelScope.launch {
            player.state.collect { p ->
                val t = p.current ?: return@collect
                if (t.videoId == lyricsVideoId && lyricsDurationMs > 0 && differentDuration(lyricsDurationMs, p.durationMs)) {
                    loadLyrics(t, p.durationMs, force = false)
                }
            }
        }
    }

    fun playPause() = player.togglePlayPause()
    fun next() = player.next()
    fun previous() = player.previous()
    fun seekTo(ms: Long) = player.seekTo(ms)
    fun skipToIndex(i: Int) = player.skipToIndex(i)
    fun toggleShuffle() = player.setShuffle(!ui.value.shuffle)
    fun cycleRepeat() = player.setRepeat(
        when (ui.value.repeat) { RepeatMode.OFF -> RepeatMode.ALL; RepeatMode.ALL -> RepeatMode.ONE; RepeatMode.ONE -> RepeatMode.OFF },
    )
    fun removeFromQueue(i: Int) = player.removeFromQueue(i)
    fun moveInQueue(from: Int, to: Int) = player.moveInQueue(from, to)
    fun playQueueItem(i: Int) = player.skipToIndex(i)
    fun shake() { viewModelScope.launch { wave.shake() } }

    fun toggleLike() { ui.value.track?.let(coordinator::toggleLike) }

    /** Дизлайк: в волне пропускает трек (с «Отменить»), вне волны — скрывает. */
    fun dislike() {
        val u = ui.value
        val t = u.track ?: return
        // Переход к следующему треку делает плеер по событию Disliked (одно событие, без лишнего Skipped).
        coordinator.rate(t, LikeStatus.DISLIKE)
        coordinator.message(
            if (u.isWave) "Трек пропущен, такие реже" else "Трек скрыт", "Отменить",
        ) { coordinator.rate(t, LikeStatus.NONE) }
    }

    fun download() {
        val t = ui.value.track ?: return
        coordinator.download(listOf(t), t.title)
    }

    fun showMenu() { ui.value.track?.let(coordinator::showTrackMenu) }
    fun waveByTrack() { ui.value.track?.let { player.playWave(WaveSeed.ByTrack(it)) } }

    fun openArtists() { ui.value.track?.artists?.let(coordinator::openArtists) }
    fun openAlbum(): Route? = ui.value.track?.album?.let { Route.Album(it.id) }
    fun navigate(route: Route) = coordinator.navigate(route)

    fun loadLyrics(force: Boolean = false) {
        val u = ui.value
        val t = u.track ?: return
        // Тайминги сверяются по длительности того, что реально играет (ui может отставать от плеера).
        val playing = player.state.value.takeIf { it.current?.videoId == t.videoId }
        val duration = playing?.durationMs?.takeIf { it > 0 } ?: u.durationMs.takeIf { it > 0 } ?: t.durationMs
        loadLyrics(t, duration, force)
    }

    private fun loadLyrics(t: Track, duration: Long?, force: Boolean) {
        val key = "${t.videoId}|${duration != null}"
        val current = _lyrics.value
        val resized = lyricsFor == key && differentDuration(lyricsDurationMs, duration)
        if (!force && !resized && lyricsFor == key && current !is LyricsUi.Error && !lyricsRetry) return
        // Повтор для того же трека: уже показанный текст не заменяем заглушкой.
        val keep = !force && !resized && lyricsFor == key && current is LyricsUi.Ready
        lyricsFor = key
        lyricsVideoId = t.videoId
        lyricsDurationMs = duration ?: 0L
        lyricsRetry = false
        lyricsJob?.cancel() // ответ на прежний трек не должен попасть в новый
        if (!keep) _lyrics.value = LyricsUi.Loading
        lyricsJob = viewModelScope.launch {
            var shown = keep
            try {
                music.lyrics(t.copy(durationMs = duration)).collect { found ->
                    ensureActive()
                    _lyrics.value = if (found == null || found.text.isBlank()) LyricsUi.Missing else LyricsUi.Ready(found, t.videoId)
                    shown = _lyrics.value is LyricsUi.Ready
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                if (shown) lyricsRetry = true else _lyrics.value = LyricsUi.Error("Не удалось загрузить текст")
            }
        }
    }

    fun startSleep(minutes: Int) = sleepTimer.start(minutes)
    fun startSleepEndOfTrack() = sleepTimer.startEndOfTrack()
    fun extendSleep(minutes: Int) = sleepTimer.extend(minutes)
    fun cancelSleep() = sleepTimer.cancel()
}
