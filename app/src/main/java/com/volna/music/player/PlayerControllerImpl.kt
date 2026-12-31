package com.volna.music.player

import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.google.common.collect.ImmutableList
import com.volna.music.di.AppScope
import com.volna.music.domain.CorrectedDurations
import com.volna.music.domain.differentDuration
import com.volna.music.domain.playingSong
import com.volna.music.domain.DownloadRepository
import com.volna.music.domain.DownloadStatus
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.NetworkMonitor
import com.volna.music.domain.PlaybackEvent
import com.volna.music.domain.PlaybackEventBus
import com.volna.music.domain.PlaybackReporter
import com.volna.music.domain.PlayerController
import com.volna.music.domain.PlayerState
import com.volna.music.domain.QueueSource
import com.volna.music.domain.RepeatMode
import com.volna.music.domain.SettingsRepository
import com.volna.music.domain.WaveEngine
import com.volna.music.domain.WaveSeed
import com.volna.music.domain.WaveSettings
import com.volna.music.domain.model.LikeStatus
import com.volna.music.domain.model.Track
import com.volna.music.player.source.NoStreamException
import com.volna.music.player.source.VolnaDataSourceFactory
import com.volna.music.player.source.VolnaLoadControl
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Реализация [PlayerController]. Владеет единственным ExoPlayer процесса; сервис [PlaybackService] строит
 * MediaSession поверх [sessionPlayer]. Все обращения к ExoPlayer — на главном потоке (публичные методы
 * сами переключаются).
 *
 * Зеркало очереди [tracks] всегда обновляется ДО изменения плеера: слушатели ExoPlayer вызываются синхронно.
 */
@Singleton
class PlayerControllerImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    @AppScope private val appScope: CoroutineScope,
    private val dataSourceFactory: VolnaDataSourceFactory,
    private val waveEngine: WaveEngine,
    private val music: MusicRepository,
    private val bus: PlaybackEventBus,
    private val downloads: DownloadRepository,
    private val network: NetworkMonitor,
    private val settings: SettingsRepository,
    reporter: PlaybackReporter,
    private val resolver: com.volna.music.domain.StreamResolver,
    val sleepTimer: SleepTimer,
    json: Json,
    private val likeRater: com.volna.music.util.LikeRater,
    private val likeStore: com.volna.music.data.likes.LikeStateStore,
    private val likeResolver: com.volna.music.data.likes.LikeStatusResolver,
    private val stats: com.volna.music.data.stats.StatsRecorder,
    private val levelsProcessor: LevelsAudioProcessor,
    private val clipSongs: com.volna.music.domain.ClipSongs,
) : PlayerController, com.volna.music.player.clip.ClipAudio {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + logExceptionHandler(TAG))
    private val snapshotStore = QueueSnapshotStore(File(context.filesDir, "player/queue.json"), json)

    private val audioTap = AudioTrackTap()

    private val player: ExoPlayer = ExoPlayer.Builder(context, levelsRenderersFactory(context, levelsProcessor, audioTap))
        .setLooper(Looper.getMainLooper())
        .setMediaSourceFactory(dataSourceFactory.createMediaSourceFactory())
        // буфер вперёд ограничен по времени и зависит от типа сети (на лету), в волне — минимальный в первые секунды
        .setLoadControl(VolnaLoadControl(dataSourceFactory.trafficMode(), waveActive = { waveMode }))
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
            /* handleAudioFocus = */ true,
        )
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .build()
        .also { // muxed itag 18 (фолбэк IOS_PRODUCER) содержит видео: играем только аудио
            it.trackSelectionParameters = it.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
        }

    // ───── кроссфейд: основной плеер = входящий трек, «призрак» доигрывает хвост предыдущего ─────
    private val ghost = GhostVoice {
        ExoPlayer.Builder(context, androidx.media3.exoplayer.DefaultRenderersFactory(context).setEnableDecoderFallback(true))
            .setLooper(Looper.getMainLooper())
            // ТЕ ЖЕ источники и кэш, что у основного плеера (volna:// → файл/URL, Range-куски, заголовки, кэш стриминга)
            .setMediaSourceFactory(dataSourceFactory.createMediaSourceFactory())
            .setLoadControl(VolnaLoadControl(dataSourceFactory.trafficMode()))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                /* handleAudioFocus = */ false, // фокусом владеет основной плеер, пауза/потеря синхронизируются
            )
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
            .also { it.trackSelectionParameters = it.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build() }
    }
    private val crossfade = CrossfadeCoordinator(
        main = player,
        ghost = ghost,
        clock = androidx.media3.common.util.Clock.DEFAULT,
        looper = Looper.getMainLooper(),
        seconds = { settings.settings.value.crossfadeSeconds },
        nextTrack = ::nextTrackInfo,
        advanceMain = { leaving(LeaveKind.ENDED) { player.seekToNextMediaItem() } }, // дослушано, а не пропуск
        onGhostTail = { ms -> tracker.addTail(ms) },
        ghostMayNeedNetwork = { item -> item.mediaId !in downloadedIds && dataSourceFactory.trafficMode()().constrained },
    )
    @Volatile private var nextReadyId: String? = null
    private val headPrefetchedId = java.util.concurrent.atomic.AtomicReference<String?>(null)

    /** Плеер для MediaSession: «следующий/предыдущий» из уведомления и с гарнитуры идут через контроллер. */
    val sessionPlayer: Player = SessionPlayer(player)

    private val audioRoute: AudioRouteMonitor = AudioRouteMonitor(context, tap = audioTap, onChanged = {
        DiagLog.d("Route", "маршрут звука изменился: ${audioRoute.current().kind}")
        publish()
    })

    private val _state = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = _state.asStateFlow()

    // ───── состояние очереди (только главный поток) ─────
    private val tracks = ArrayList<Track>()
    @Volatile private var source: QueueSource? = null
    private var waveSettings: WaveSettings? = null
    private val waveMode get() = source is QueueSource.Wave
    private var waveLoading = false
    private var errorMessage: String? = null
    private var consecutiveErrors = 0
    private var pendingLeave: LeaveKind? = null
    private var lastDurationMs = 0L
    private var downloadedIds: Set<String> = emptySet()
    private var likeEnsuredFor: String? = null
    private var userTouched = false
    /** Трек, который уже перезапускали с AAC после сбоя Opus-декодера (один повтор на трек). */
    private var opusRetriedFor: String? = null
    /** Нажатия «следующий», пришедшие, пока волна ещё догружает трек (выполним по очереди). */
    private var extraWaveSkips = 0
    private var lastCurrentId: String? = null

    private var waveStartJob: Job? = null
    private var nextJob: Job? = null
    /** Клипы из выпусков, для которых песню уже спрашивали. */
    private val songAsked = HashSet<String>()
    /** Явный запуск клипа из выпуска, ждущий его песню. */
    private var songJob: Job? = null
    /**
     * videoId этого клипа, пока песня не узнана: он уже текущий и «грузится», поток не открыт (плеер в IDLE).
     * Начинать ли играть, когда песня узнается, — это playWhenReady: любая пауза (гарнитура, отключение наушников,
     * таймер сна, уведомление) сбрасывает его сама.
     */
    private var songWaiting: String? = null
    /** Идёт замена клипа на песню под тем же номером: для слушателя это не переход и не смена режима. */
    private var swappingCurrent = false
    private var swapJob: Job? = null
    private var tickerJob: Job? = null
    private var restoreJob: Job? = null
    private var tickCount = 0

    private var session: MediaSession? = null
    private var binder: MediaController? = null
    private var controllerFuture: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null
    private var persistVersion = 0L
    private var lastButtonsKey: Pair<String?, LikeStatus>? = null

    private val tracker = PlaybackTracker(
        bus = bus,
        reporter = reporter,
        sendHistory = { settings.loaded.first { it }; settings.settings.value.sendHistoryToYoutube },
        scope = appScope,
        listens = stats,
        offline = { currentTrack()?.videoId.let { it != null && it in downloadedIds } || !network.isOnline.value },
    )

    private val missingArtists = com.volna.music.domain.MissingArtists(scope, { music.track(it) }) { id, artists ->
        mainHandler.post { safely(TAG) { setArtists(id, artists) } }
    }

    private val feeder = WaveFeeder(
        engine = waveEngine,
        scope = scope,
        queue = object : WaveQueue {
            override fun ahead(): Int = (player.mediaItemCount - 1 - player.currentMediaItemIndex).coerceAtLeast(0)
            override fun append(tracks: List<Track>) = appendTracks(tracks)
        },
        onError = { e ->
            errorMessage = if (!network.isOnline.value) "Нет сети: не удалось получить следующие треки волны"
            else "Не удалось получить следующие треки волны"
            publish()
        },
    )

    private val heartbeat = object : Runnable {
        override fun run() {
            safely(TAG) {
                val busy = player.playWhenReady || player.isPlaying
                if (player.mediaItemCount > 0 && busy) {
                    DiagLog.d("Beat", "main: ${DiagLog.stateName(player.playbackState)} play=${player.isPlaying} pwr=${player.playWhenReady} " +
                        "pos=${player.currentPosition} buf=${player.bufferedPosition} vol=${player.volume} " +
                        "i=${player.currentMediaItemIndex}/${player.mediaItemCount} ghost=${ghost.isPlaying}@${ghost.positionMs} " +
                        "online=${network.isOnline.value}")
                }
            }
            mainHandler.postDelayed(this, if (player.playWhenReady) 2000L else 10_000L)
        }
    }

    init {
        DiagLog.init(context)
        DiagLog.attach(player, "main")
        mainHandler.postDelayed(heartbeat, 2000L)
        player.addListener(PlayerListener())
        audioRoute.start()
        player.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
            override fun onAudioTrackInitialized(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, c: androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig) = audioRoute.onAudioTrackEvent()
            override fun onAudioTrackReleased(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, c: androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig) = audioRoute.onAudioTrackEvent()
        })
        scope.launch { downloads.downloads.collect { list -> safely(TAG) {
            downloadedIds = list.filter { it.status == DownloadStatus.DONE }.mapTo(HashSet()) { it.track.videoId }
            publish()
        } } }
        scope.launch { bus.events.collect { e -> safely(TAG) { onBusEvent(e) } } }
        // синк с аккаунтом/ответ next/оценки из других мест меняют хранилище → обновляем состояние и кнопки уведомления
        // дизлайк (оптимистичный или узнанный из YouTube) убирает трек из очереди волны сразу, не дожидаясь ответа сервера
        scope.launch {
            var prev = emptyMap<String, LikeStatus>()
            likeStore.statuses.collect { map ->
                safely(TAG) {
                    for ((id, st) in map) if (st == LikeStatus.DISLIKE && prev[id] != LikeStatus.DISLIKE) dropUpcomingWave(id)
                    prev = map
                    publish()
                }
            }
        }
        scope.launch { network.isOnline.collect { online -> safely(TAG) { DiagLog.d("Net", "онлайн=$online"); if (online) feeder.refill() } } }
        scope.launch { sleepTimer.fired.collect { safely(TAG) { player.pause() } } }
        scope.launch { sleepTimer.state.map { it is SleepTimerState.EndOfTrack }.distinctUntilChanged()
            .collect { eot -> safely(TAG) { player.pauseAtEndOfMediaItems = eot } } }
        restoreJob = scope.launch { restore() }
    }

    // ───────────── Для клипа на фоне (только главный поток) ─────────────

    override val audioPositionMs: Long get() = player.currentPosition.coerceAtLeast(0)
    override val audioAdvancing: Boolean get() = player.isPlaying
    override val audioBufferedAheadMs: Long get() = (player.bufferedPosition - player.currentPosition).coerceAtLeast(0)
    override val audioFullyBuffered: Boolean
        get() = player.duration.let { it != C.TIME_UNSET && it > 0 && player.bufferedPosition >= it - 500 }

    // ───────────── PlayerController ─────────────

    override fun markDropout() { DiagLog.markDropout() }

    override fun playQueue(tracks: List<Track>, startIndex: Int, source: QueueSource) = onMain {
        if (tracks.isEmpty()) return@onMain
        userTouched = true
        dropSongWait()
        songAsked.clear() // запуск пользователем: про клипы можно спросить заново
        val at = startIndex.coerceIn(0, tracks.size - 1)
        if (!needsSong(tracks[at])) {
            replaceQueue(tracks, at, source, waveSettings = null)
            startPlayback()
            return@onMain
        }
        // первым стоит клип из выпуска: прежний трек замолкает сразу, новый уже показан и грузится, пока ищется песня
        silence()
        replaceQueue(tracks, at, source, waveSettings = null)
        ensureService()
        awaitSong(at)
    }

    /** Остановить играющее, не открывая ничего взамен (позиция для статистики сохраняется). */
    private fun silence() {
        crossfade.cancel("клип вместо песни")
        player.stop()
    }

    private fun dropSongWait() {
        songJob?.cancel()
        songWaiting = null
    }

    /** Текущим стоит клип из выпуска, плеер молчит: узнать песню и начать с неё. */
    private fun awaitSong(index: Int) {
        val clip = tracks[index]
        songWaiting = clip.videoId
        player.playWhenReady = true // намерение играть; в IDLE звука нет
        songJob = scope.launch {
            val song = clipSongs.songFor(clip)
            songAsked += clip.videoId
            songWaiting = null // до замены: переход на песню — не уход пользователя
            val i = player.currentMediaItemIndex
            if (song.videoId != clip.videoId && tracks.getOrNull(i)?.videoId == clip.videoId) {
                val replaced = tracks[i].playingSong(song)
                tracks[i] = replaced
                swappingCurrent = true
                try { player.replaceCurrent(TrackMapper.toMediaItem(replaced)) } finally { swappingCurrent = false }
                lastDurationMs = 0L
                lastCurrentId = replaced.videoId
                tracker.trackSelected(replaced, source)
                missingArtists.check(replaced)
                prefetchNext()
            }
            if (player.playWhenReady) startPlayback() else { player.prepare(); persist() }
            publish()
        }
        publish()
    }

    override fun playWave(seed: WaveSeed, settings: WaveSettings?) = onMain {
        userTouched = true
        dropSongWait()
        waveStartJob?.cancel()
        nextJob?.cancel()
        waveLoading = true
        errorMessage = null
        publish()
        waveStartJob = scope.launch {
            try {
                // настройки читаются с диска асинхронно — до загрузки там значения по умолчанию
                val ws = settings ?: this@PlayerControllerImpl.settings.let { it.loaded.first { l -> l }; it.settings.value.wave }
                val initial = feeder.start(seed, ws)
                waveLoading = false
                replaceQueue(initial, 0, QueueSource.Wave(seed), ws, keepFeeder = true)
                startPlayback()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                waveLoading = false
                errorMessage = if (!network.isOnline.value) "Нет сети: волна недоступна, пока нет скачанных треков"
                else "Не удалось запустить волну"
                publish()
            }
        }
    }

    override fun togglePlayPause() = onMain {
        userTouched = true
        ensureService()
        val st = player.playbackState
        if (player.mediaItemCount == 0) return@onMain
        if (songWaiting != null) { player.playWhenReady = !player.playWhenReady; publish(); return@onMain } // клип не открываем
        if (player.playWhenReady && st != Player.STATE_ENDED && st != Player.STATE_IDLE) {
            player.pause()
        } else {
            errorMessage = null
            if (st == Player.STATE_IDLE) player.prepare()
            if (st == Player.STATE_ENDED) player.seekTo(0, 0)
            player.play()
        }
    }

    override fun next() = onMain { userTouched = true; skipForward(LeaveKind.SKIPPED) }

    override fun previous() = onMain {
        userTouched = true
        if (player.currentPosition > PREVIOUS_RESTART_THRESHOLD_MS || !player.hasPreviousMediaItem()) {
            player.seekTo(0)
        } else {
            switchTrack(LeaveKind.SILENT) { player.seekToPreviousMediaItem() }
        }
        player.play()
    }

    override fun seekTo(positionMs: Long) = onMain { player.seekTo(positionMs.coerceAtLeast(0)); publish() }

    override fun skipToIndex(index: Int): Unit = onMain {
        if (index !in tracks.indices) return@onMain
        userTouched = true
        errorMessage = null
        if (songWaiting != null && index == player.currentMediaItemIndex) return@onMain
        dropSongWait()
        if (index != player.currentMediaItemIndex && needsSong(tracks[index])) {
            crossfade.cancel("клип вместо песни")
            leaving(LeaveKind.SKIPPED) { player.stop(); player.seekTo(index, 0) }
            ensureService()
            awaitSong(index)
            return@onMain
        }
        if (index == player.currentMediaItemIndex) leaving(LeaveKind.SKIPPED) { player.seekTo(index, 0) } // рестарт того же трека — не кроссфейд
        else {
            // действие может выполниться через ~300 мс, когда очередь уже сдвинулась: цель ищем по videoId в момент выполнения
            val id = tracks[index].videoId
            switchTrack(LeaveKind.SKIPPED) {
                QueueLogic.resolveIndex(tracks.map { it.videoId }, id, index)?.let { player.seekTo(it, 0) }
            }
        }
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
    }

    override fun playNext(track: Track) = onMain {
        if (tracks.isEmpty()) { playQueue(listOf(track)); return@onMain }
        val at = (player.currentMediaItemIndex + 1).coerceIn(0, tracks.size)
        tracks.add(at, track)
        player.addMediaItem(at, TrackMapper.toMediaItem(track))
        persist()
    }

    override fun addToQueue(tracks: List<Track>) = onMain {
        if (tracks.isEmpty()) return@onMain
        if (this.tracks.isEmpty()) { playQueue(tracks); return@onMain }
        this.tracks.addAll(tracks)
        player.addMediaItems(tracks.map(TrackMapper::toMediaItem))
        persist()
    }

    override fun removeFromQueue(index: Int) = onMain {
        if (index !in tracks.indices) return@onMain
        tracks.removeAt(index)
        leaving(LeaveKind.SILENT) { player.removeMediaItem(index) }
        if (tracks.isEmpty()) { source = null; feeder.stop() }
        persist()
        if (waveMode) feeder.refill()
    }

    override fun moveInQueue(from: Int, to: Int) = onMain {
        if (from !in tracks.indices || to !in tracks.indices || from == to) return@onMain
        tracks.add(to, tracks.removeAt(from))
        player.moveMediaItem(from, to)
        persist()
    }

    override fun setRepeat(mode: RepeatMode) = onMain {
        // В волне «повторить всё» бессмысленно: очередь бесконечна.
        val effective = if (waveMode && mode == RepeatMode.ALL) RepeatMode.OFF else mode
        player.repeatMode = when (effective) {
            RepeatMode.OFF -> Player.REPEAT_MODE_OFF
            RepeatMode.ALL -> Player.REPEAT_MODE_ALL
            RepeatMode.ONE -> Player.REPEAT_MODE_ONE
        }
        publish()
    }

    override fun setShuffle(enabled: Boolean) = onMain {
        if (waveMode) return@onMain // порядок волны определяет движок
        player.shuffleModeEnabled = enabled
        publish()
    }

    // ───────────── Для сервиса/уведомления ─────────────

    /** Лайк из уведомления: то же, что делает UI (MusicRepository.rate + событие в шину). */
    fun toggleLikeCurrent() = onMain {
        val t = currentTrack() ?: return@onMain
        val now = likeStore.resolve(t)
        if (now == LikeStatus.LIKE) rate(t, LikeStatus.NONE) else rate(t, LikeStatus.LIKE)
    }

    fun dislikeCurrent() = onMain {
        val t = currentTrack() ?: return@onMain
        val now = likeStore.resolve(t)
        if (now == LikeStatus.DISLIKE) {
            rate(t, LikeStatus.NONE)
        } else {
            rate(t, LikeStatus.DISLIKE)
            skipForward(LeaveKind.SILENT, instant = true) // дизлайк: без 2,5-секундного кроссфейда
        }
    }

    internal fun attachSession(session: MediaSession?) {
        this.session = session
        lastButtonsKey = null
        updateButtons()
    }

    internal fun onServiceDestroyed() = onMain {
        cancelCrossfade()
        // Прослушивание не должно потеряться: финал без ложного «пропуска» (INTERRUPTED).
        tracker.interrupted(player.currentPosition, effectiveDuration())
        crossfade.release()
        persist()
        releaseController()
        session = null
    }

    /** Для возобновления по кнопке гарнитуры после смерти процесса. */
    internal suspend fun awaitRestored() { restoreJob?.join() }

    /** MediaItem текущей очереди с позицией — для MediaSession.Callback.onPlaybackResumption. */
    internal fun resumptionItems(): Triple<List<MediaItem>, Int, Long>? {
        if (tracks.isEmpty()) return null
        return Triple(tracks.map(TrackMapper::toMediaItem), player.currentMediaItemIndex.coerceAtLeast(0), player.currentPosition)
    }

    internal fun isPlayingOrWillPlay(): Boolean = player.playWhenReady

    /**
     * Клавиша-переключатель гарнитуры, пока ищется песня: media3 для плеера в IDLE поняла бы её как «играть»,
     * а для пользователя это «стоп». @return true — обработано.
     */
    internal fun toggleWhileWaiting(): Boolean {
        if (songWaiting == null) return false
        togglePlayPause()
        return true
    }

    internal fun pauseForServiceStop() = onMain { player.pause(); persist() }

    // ───────────── Очередь ─────────────

    private fun replaceQueue(newTracks: List<Track>, startIndex: Int, newSource: QueueSource, waveSettings: WaveSettings?, keepFeeder: Boolean = false) {
        // Текущий трек покидается вручную: Skipped/Completed считаем ДО замены (позиция ещё актуальна).
        tracker.left(LeaveKind.SKIPPED, player.currentPosition, effectiveDuration())
        dropSongWait()
        cancelCrossfade()
        nextJob?.cancel()
        extraWaveSkips = 0
        waveLoading = false // отменённый playWave/«следующий» не должен оставить вечную буферизацию
        if (!keepFeeder) {
            waveStartJob?.cancel()
            feeder.stop()
        }
        source = newSource
        this.waveSettings = waveSettings
        errorMessage = null
        consecutiveErrors = 0
        tracks.clear()
        tracks.addAll(newTracks)
        player.shuffleModeEnabled = if (newSource is QueueSource.Wave) false else player.shuffleModeEnabled
        if (newSource is QueueSource.Wave && player.repeatMode == Player.REPEAT_MODE_ALL) player.repeatMode = Player.REPEAT_MODE_OFF
        player.setMediaItems(newTracks.map(TrackMapper::toMediaItem), startIndex, 0L)
    }

    /** Артист нашёлся уже после запуска: очередь, уведомление и статистика получают его без перезапуска трека. */
    private fun setArtists(videoId: String, artists: List<com.volna.music.domain.model.ArtistRef>) {
        var changed = false
        for (i in tracks.indices) {
            if (tracks[i].videoId != videoId || tracks[i].artists.isNotEmpty()) continue
            val t = tracks[i].copy(artists = artists)
            tracks[i] = t
            changed = true
            // тот же адрес: ExoPlayer меняет только описание, буфер и позиция остаются
            if (i < player.mediaItemCount && player.getMediaItemAt(i).mediaId == videoId) player.replaceMediaItem(i, TrackMapper.toMediaItem(t))
        }
        if (!changed) return
        currentTrack()?.let { tracker.update(it) }
        publish()
        persist()
    }

    private fun startPlayback() {
        ensureService()
        player.prepare()
        player.play()
        persist()
    }

    private fun appendTracks(more: List<Track>) {
        if (more.isEmpty() || !waveMode) return
        tracks.addAll(more)
        player.addMediaItems(more.map(TrackMapper::toMediaItem))
        trimWaveHistory()
        prefetchNext()
        persist()
        publish()
    }

    /** Заранее резолвим поток следующего трека (качество по текущей сети), чтобы переход был без паузы. */
    private fun prefetchNext() {
        val next = tracks.getOrNull(player.currentMediaItemIndex + 1) ?: return
        if (next.videoId in downloadedIds || !network.isOnline.value) return
        if (needsSong(next)) return // сначала песня вместо клипа: [swapUpcoming] потом позовёт нас снова
        appScope.launch {
            settings.loaded.first { it }
            val quality = StreamQualityPolicy.pick(settings.settings.value, network.isWifi.value)
            com.volna.music.util.runCatchingCancellable { resolver.prefetch(next.videoId, quality) }
            // Кроссфейд начинаем только если поток следующего трека уже разрешён (повторный resolve — из кэша).
            if (settings.settings.value.crossfadeSeconds > 0) {
                com.volna.music.util.runCatchingCancellable { resolver.resolve(next.videoId, quality) }
                    .onSuccess { info ->
                        nextReadyId = next.videoId
                        scope.launch { correctDuration(tracks.indexOfFirst { it.videoId == next.videoId }, info.durationMs) }
                    }
            }
            // Заранее — только начало трека (заголовок + несколько секунд) в кэш: мгновенный старт/кроссфейд без лишнего трафика.
            if (headPrefetchedId.getAndSet(next.videoId) != next.videoId) {
                val bytes = com.volna.music.util.runCatchingCancellable {
                    withContext(Dispatchers.IO) { dataSourceFactory.prefetchHead(next.videoId) }
                }
                bytes.onSuccess { android.util.Log.d(TAG, "предзагрузка начала ${next.videoId}: $it байт") }
                    .onFailure { headPrefetchedId.compareAndSet(next.videoId, null) }
            }
        }
    }

    // ───────────── Клипы вместо песен и настоящая длина ─────────────

    private fun needsSong(t: Track) = clipSongs.candidate(t) && t.videoId !in songAsked &&
        t.videoId !in downloadedIds && network.isOnline.value

    /** Следующим стоит клип из выпуска: узнать песню заранее и подменить его в очереди. */
    private fun swapUpcoming() {
        if (swapJob?.isActive == true) return
        val next = tracks.getOrNull(player.nextMediaItemIndex) ?: return
        if (!needsSong(next)) return
        swapJob = scope.launch(Dispatchers.Main) { // не из самого слушателя плеера
            swapClip(next)
            prefetchNext()
        }
    }

    /** @return то, что теперь стоит в очереди на месте [clip] (сам [clip], если песни нет). Играющий не трогаем. */
    private suspend fun swapClip(clip: Track): Track {
        val song = clipSongs.songFor(clip)
        songAsked += clip.videoId
        if (song.videoId == clip.videoId || currentTrack()?.videoId == clip.videoId) return clip
        for (i in tracks.indices) {
            if (tracks[i].videoId != clip.videoId) continue
            val replaced = tracks[i].playingSong(song)
            tracks[i] = replaced
            player.replaceKeepingOrder(i, TrackMapper.toMediaItem(replaced))
        }
        persist()
        return song
    }

    /** Поток оказался другой длины, чем в метаданных: дальше очередь, статистика и текст идут с настоящей. */
    private fun correctDuration(index: Int, realMs: Long?) {
        val t = tracks.getOrNull(index) ?: return
        val promised = t.durationMs ?: return
        if (realMs == null || !differentDuration(promised, realMs)) return
        DiagLog.d(TAG, "длина ${t.videoId}: в метаданных ${promised / 1000} с, у потока ${realMs / 1000} с")
        CorrectedDurations.note(t.videoId, promised) // до публикации: по этой пометке переспрашивается текст
        val fixed = t.copy(durationMs = realMs)
        tracks[index] = fixed
        tracker.update(fixed)
    }

    // ───────────── Кроссфейд ─────────────

    private fun isNextReady(next: Track): Boolean = next.videoId in downloadedIds || nextReadyId == next.videoId

    private fun nextTrackInfo(nextIndex: Int): NextTrackInfo? {
        val next = tracks.getOrNull(nextIndex) ?: return null
        val cfg = settings.settings.value
        val blocked = CrossfadePlanner.blocksSameAlbum(tracks.getOrNull(player.currentMediaItemIndex), next, cfg.crossfadeSkipSameAlbum)
        return NextTrackInfo(ready = isNextReady(next), blocked = blocked, durationMs = next.durationMs)
    }

    private fun cancelCrossfade() = crossfade.cancel("сброс")

    /** Храним ограниченную историю волны для «Назад». */
    private fun trimWaveHistory() {
        while (player.currentMediaItemIndex > WAVE_HISTORY_LIMIT && tracks.isNotEmpty()) {
            tracks.removeAt(0)
            player.removeMediaItem(0)
        }
    }

    private fun hasNextNow(): Boolean = if (waveMode) player.currentMediaItemIndex < tracks.size - 1 else player.hasNextMediaItem()

    /**
     * [instant] — без кроссфейда (дизлайк): уходящий трек сразу заменяется следующим.
     * Следующий трек проверяется ПОВТОРНО в момент выполнения действия: при быстрых нажатиях действия копятся и
     * выполняются пачкой, лишний seekToNext стал бы пустым — тогда ждём/запрашиваем трек у волны.
     */
    private fun skipForward(kind: LeaveKind, instant: Boolean = false) {
        if (tracks.isEmpty()) return
        errorMessage = null
        // «следующий» раньше, чем узнали песню для стоящего следом клипа: так же, как нажатие на него
        val upcoming = player.nextMediaItemIndex
        if (!waveMode && !instant && upcoming != C.INDEX_UNSET && tracks.getOrNull(upcoming)?.let(::needsSong) == true) {
            skipToIndex(upcoming)
            return
        }
        if (hasNextNow()) {
            if (instant) {
                crossfade.cancel("быстрый пропуск")
                leaving(kind) { stepNext(kind) }
            } else switchTrack(kind) { stepNext(kind) }
        } else if (waveMode) {
            waitForNext(kind, instant) // в волне «следующий» всегда возможен
        }
    }

    private fun stepNext(kind: LeaveKind) {
        if (hasNextNow()) {
            player.seekToNextMediaItem()
            player.play()
            if (waveMode) feeder.refill()
        } else if (waveMode) waitForNext(kind, false)
    }

    private fun waitForNext(kind: LeaveKind, instant: Boolean) {
        if (nextJob?.isActive == true) { if (extraWaveSkips < MAX_QUEUED_SKIPS) extraWaveSkips++; return }
        nextJob = scope.launch {
            waveLoading = true
            publish()
            try {
                do {
                    if (!feeder.ensureNext()) { extraWaveSkips = 0; break }
                    if (instant) { crossfade.cancel("быстрый пропуск"); leaving(kind) { stepNext(kind) } }
                    else switchTrack(kind) { stepNext(kind) }
                    val more = extraWaveSkips > 0
                    if (more) extraWaveSkips--
                } while (more)
            } finally { waveLoading = false }
            publish()
        }
    }

    /** Ручная смена трека: с кроссфейдом (если включён и возможен) или мгновенно; [block] вызовется в любом случае. */
    private inline fun switchTrack(kind: LeaveKind, crossinline block: () -> Unit) {
        crossfade.manualSwitch { leaving(kind) { block() } }
    }

    /** Намерение «как мы покидаем трек» живёт ровно на время вызова плеера (слушатели вызываются синхронно). */
    private inline fun leaving(kind: LeaveKind, block: () -> Unit) {
        pendingLeave = kind
        try { block() } finally { pendingLeave = null }
    }

    private fun effectiveDuration(): Long =
        player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: lastDurationMs.takeIf { it > 0 } ?: currentTrack()?.durationMs ?: 0L

    private fun currentTrack(): Track? = tracks.getOrNull(player.currentMediaItemIndex)

    // ───────────── Ошибки ─────────────

    /** Сбой декодера на Opus: помечаем Opus неподдерживаемым на сессию и повторяем ЭТОТ трек с AAC (один раз на трек). */
    private fun retryWithAac(error: PlaybackException): Boolean {
        val track = currentTrack() ?: return false
        val rendererMime = (error as? androidx.media3.exoplayer.ExoPlaybackException)?.rendererFormat?.sampleMimeType
        if (!QueueLogic.isOpusDecoderFailure(error.errorCode, rendererMime, readStreamTech(player)?.codec)) return false
        if (opusRetriedFor == track.videoId) return false
        opusRetriedFor = track.videoId
        com.volna.music.data.stream.QualityMapper.opusEnabled = false
        resolver.forget(track.videoId)
        DiagLog.w(TAG, "Opus не воспроизвёлся (${error.errorCodeName}): повтор трека ${track.videoId} с AAC, Opus отключён до перезапуска")
        player.seekTo(player.currentMediaItemIndex, player.currentPosition.coerceAtLeast(0))
        player.prepare()
        player.play()
        return true
    }

    private fun handlePlayerError(error: PlaybackException) {
        if (retryWithAac(error)) return
        val cause = generateSequence<Throwable>(error) { it.cause }
        val message = when {
            cause.any { it is NoStreamException } -> "Нет сети, а этот трек не скачан"
            !network.isOnline.value -> "Нет сети, а этот трек не скачан"
            cause.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull() != null ->
                "Трек сейчас недоступен (HTTP ${cause.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().first().responseCode})"
            else -> "Не удалось воспроизвести трек"
        }
        errorMessage = message
        consecutiveErrors++
        val offline = !network.isOnline.value
        val from = player.currentMediaItemIndex
        // Следующий доступный: офлайн — ближайший скачанный, онлайн — просто следующий.
        val target = ((from + 1) until tracks.size).firstOrNull { !offline || tracks[it].videoId in downloadedIds }
        if (consecutiveErrors <= MAX_CONSECUTIVE_ERRORS && target != null) {
            leaving(LeaveKind.SILENT) { player.seekTo(target, 0) }
            player.prepare()
            player.play()
        } else if (consecutiveErrors <= MAX_CONSECUTIVE_ERRORS && waveMode && !offline) {
            scope.launch {
                if (feeder.ensureNext()) {
                    leaving(LeaveKind.SILENT) { player.seekTo(from + 1, 0) }
                    player.prepare()
                    player.play()
                }
                publish()
            }
        } else if (offline) {
            errorMessage = "Нет сети, а в очереди нет скачанных треков"
        }
        publish()
    }

    // ───────────── Слушатель плеера ─────────────

    private inner class PlayerListener : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            publish()
            swapUpcoming()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) {
                crossfade.onIncomingPlaying()
                audioRoute.onPlaybackStarted()
                consecutiveErrors = 0
                errorMessage = null
                tracker.playing()
                startTicker()
            } else {
                tracker.paused()
                stopTicker()
                persist()
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (swappingCurrent) return
            lastDurationMs = 0L
            crossfade.onForeignTransition() // новый трек не из кроссфейда: сбросить прогрев/громкость
            val t = currentTrack()
            if (songWaiting != null && t?.videoId != songWaiting) {
                // пользователь ушёл с ждущего клипа (вперёд, назад, убрал из очереди)
                dropSongWait()
                player.prepare()
            }
            if (t != null && mediaItem != null) {
                tracker.trackSelected(t, source)
                if (player.isPlaying) tracker.playing()
                missingArtists.check(t)
            }
            val prevIdx = lastCurrentId?.let { id -> tracks.indexOfFirst { it.videoId == id } } ?: -1
            val forward = prevIdx < 0 || player.currentMediaItemIndex > prevIdx
            lastCurrentId = currentTrack()?.videoId
            if (waveMode) {
                feeder.refill()
                trimWaveHistory()
                // дизлайкнутый трек не должен играть (мог попасть в очередь до дизлайка): идём вперёд; «Назад» в историю не трогаем
                val cur = currentTrack()
                if (forward && cur != null && likeStore.resolve(cur) == LikeStatus.DISLIKE) {
                    val id = cur.videoId
                    mainHandler.post { if (currentTrack()?.videoId == id && waveMode) skipForward(LeaveKind.SILENT, instant = true) }
                }
            }
            prefetchNext()
            persist()
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (swappingCurrent) return
            crossfade.onDiscontinuity(reason) // перемотка/ручной переход отменяют кроссфейд
            val itemChanged = oldPosition.mediaItemIndex != newPosition.mediaItemIndex ||
                reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION
            if (!itemChanged || tracker.currentTrack == null) return
            val kind = when (reason) {
                Player.DISCONTINUITY_REASON_AUTO_TRANSITION -> LeaveKind.ENDED
                Player.DISCONTINUITY_REASON_REMOVE -> pendingLeave ?: LeaveKind.SILENT
                else -> pendingLeave ?: LeaveKind.SKIPPED
            }
            pendingLeave = null
            tracker.left(kind, oldPosition.positionMs, lastDurationMs.takeIf { it > 0 } ?: tracker.currentTrack?.durationMs ?: 0L)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                player.duration.takeIf { it != C.TIME_UNSET && it > 0 }?.let { lastDurationMs = it }
            }
            if (playbackState == Player.STATE_ENDED) {
                // Последний трек очереди доигран: перехода нет, событие завершения выдаём здесь.
                tracker.left(LeaveKind.ENDED, player.duration.takeIf { it > 0 } ?: lastDurationMs, effectiveDuration())
                if (waveMode) feeder.refill()
                persist()
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            crossfade.onPlayWhenReadyChanged(playWhenReady)
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) sleepTimer.onTrackEnded()
        }

        override fun onRepeatModeChanged(repeatMode: Int) { if (!swappingCurrent) persist() }
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) { if (!swappingCurrent) persist() }

        override fun onPlayerError(error: PlaybackException) { crossfade.onMainError(); handlePlayerError(error) }
    }

    // ───────────── Лайки ─────────────

    private fun rate(track: Track, status: LikeStatus) {
        val previous = likeStore.resolve(track)
        if (previous == status) return
        // LikeRater сразу пишет оптимистичный статус в хранилище (publish() подхватит его через подписку),
        // откат при ошибке — тоже через хранилище; события Liked/Disliked/Unliked уйдут в шину после успеха сервера
        likeRater.rate(track, status, previous, source)
        publish()
    }

    override fun skipDisliked(videoId: String) = onMain {
        if (currentTrack()?.videoId == videoId) skipForward(LeaveKind.SILENT, instant = true)
    }

    private fun onBusEvent(e: PlaybackEvent) {
        when (e) {
            is PlaybackEvent.Liked -> likeStore.recordRated(e.track.videoId, LikeStatus.LIKE)
            is PlaybackEvent.Unliked -> likeStore.recordRated(e.track.videoId, LikeStatus.NONE)
            is PlaybackEvent.Disliked -> { likeStore.recordRated(e.track.videoId, LikeStatus.DISLIKE); dropUpcomingWave(e.track.videoId) }
            else -> return
        }
        publish()
    }

    /** Волна: дизлайкнутый трек, уже стоящий в очереди плеера впереди, убираем (он не должен заиграть). */
    private fun dropUpcomingWave(videoId: String) {
        if (!waveMode) return
        val cur = player.currentMediaItemIndex
        var removed = false
        for (i in QueueLogic.upcomingIndices(tracks.map { it.videoId }, cur, videoId).reversed()) {
            tracks.removeAt(i); player.removeMediaItem(i); removed = true
        }
        if (removed) { feeder.refill(); persist() }
    }

    private fun updateButtons() {
        val s = session ?: return
        val t = currentTrack()
        val like = t?.let { likeStore.resolve(it) } ?: LikeStatus.NONE
        val key = t?.videoId to like
        if (key == lastButtonsKey) return
        lastButtonsKey = key
        s.setMediaButtonPreferences(LikeButtons.build(like))
    }

    // ───────────── Состояние ─────────────

    private fun publish() {
        val idx = player.currentMediaItemIndex
        // зеркало очереди меняется раньше плеера: длину берём только у того же самого трека
        if (player.currentMediaItem?.mediaId == tracks.getOrNull(idx)?.videoId) {
            correctDuration(idx, player.duration.takeIf { it != C.TIME_UNSET && it > 0 })
        }
        val raw = tracks.getOrNull(idx)
        val current = raw?.let { it.copy(likeStatus = likeStore.resolve(it)) }
        if (raw != null && raw.videoId != likeEnsuredFor) {
            likeEnsuredFor = raw.videoId
            likeResolver.ensure(raw.videoId) // статус неизвестен → спросим YouTube в фоне (один раз на трек)
        }
        val st = player.playbackState
        val dur = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: current?.durationMs ?: 0L
        _state.value = PlayerState(
            current = current,
            isPlaying = player.playWhenReady && (st == Player.STATE_READY || st == Player.STATE_BUFFERING),
            isBuffering = st == Player.STATE_BUFFERING || waveLoading || songWaiting != null,
            positionMs = player.currentPosition.coerceAtLeast(0),
            bufferedMs = player.bufferedPosition.coerceAtLeast(0),
            durationMs = dur,
            queue = tracks.toList(),
            currentIndex = if (tracks.isEmpty()) -1 else idx,
            repeat = when (player.repeatMode) {
                Player.REPEAT_MODE_ALL -> RepeatMode.ALL
                Player.REPEAT_MODE_ONE -> RepeatMode.ONE
                else -> RepeatMode.OFF
            },
            shuffle = player.shuffleModeEnabled,
            source = source,
            isOffline = raw != null && raw.videoId in downloadedIds,
            error = errorMessage,
            streamTech = readStreamTech(player)?.let { tech ->
                // у webm/opus ExoPlayer часто не знает битрейт — берём из разрешённого потока (itag/averageBitrate)
                if (tech.bitrateKbps != null || raw == null) tech
                else resolver.knownBitrate(raw.videoId)?.let { tech.copy(bitrateKbps = (it + 500) / 1000) } ?: tech
            },
            audioOutput = audioRoute.current(),
        )
        updateButtons()
    }

    /** Позиция обновляется раз в 250 мс (контракт: не реже 500 мс), история YouTube — через tracker.progress. */
    private fun startTicker() {
        if (tickerJob?.isActive == true) return
        tickerJob = scope.launch {
            while (true) {
                publish()
                tracker.progress(player.currentPosition)
                safely(TAG) { crossfade.maybeStart() }
                if (++tickCount % PERSIST_EVERY_TICKS == 0) persist()
                delay(TICK_MS)
            }
        }
    }

    private fun stopTicker() {
        tickerJob?.cancel()
        tickerJob = null
        publish()
    }

    // ───────────── Сохранение/восстановление ─────────────

    private fun persist() {
        if (tracks.isEmpty()) return
        val snap = QueueSnapshot.of(
            tracks.toList(), player.currentMediaItemIndex.coerceAtLeast(0), player.currentPosition.coerceAtLeast(0),
            player.shuffleModeEnabled, state.value.repeat, source, waveSettings,
        )
        val version = ++persistVersion
        appScope.launch(Dispatchers.IO) { snapshotStore.saveOrdered(version, snap) }
    }

    private suspend fun restore() {
        val snap = withContext(Dispatchers.IO) { snapshotStore.load() } ?: return
        if (userTouched || tracks.isNotEmpty()) return
        val all = snap.toTracks()
        val src = snap.toSource()
        // волна: дизлайкнутые (в приложении или YouTube) из сохранённой очереди не восстанавливаем
        // Только быстрое хранилище оценок: тяжёлый filterAllowed движка ждёт его полной загрузки и задерживал бы очередь и resume по гарнитуре.
        val allowed = if (src is QueueSource.Wave) all.filter { likeStore.resolve(it) != LikeStatus.DISLIKE }.mapTo(HashSet()) { it.videoId } else null
        val restored = if (allowed == null) all else all.filterIndexed { i, t -> i < snap.index || t.videoId in allowed }
        if (restored.isEmpty() || userTouched || tracks.isNotEmpty()) return
        val index = snap.index.coerceIn(0, restored.size - 1)
        source = src
        waveSettings = snap.toWaveSettings()
        tracks.addAll(restored)
        player.shuffleModeEnabled = snap.shuffle && source !is QueueSource.Wave
        player.repeatMode = when (snap.toRepeat()) {
            RepeatMode.ALL -> Player.REPEAT_MODE_ALL
            RepeatMode.ONE -> Player.REPEAT_MODE_ONE
            RepeatMode.OFF -> Player.REPEAT_MODE_OFF
        }
        // Без prepare(): после запуска приложения не качаем аудио, пока пользователь не нажмёт play.
        val curGone = allowed != null && all.getOrNull(snap.index)?.videoId?.let { it !in allowed } == true
        player.setMediaItems(restored.map(TrackMapper::toMediaItem), index, if (curGone) 0L else snap.positionMs)
        (source as? QueueSource.Wave)?.let { feeder.resume(it.seed, waveSettings ?: WaveSettings()); feeder.refill() }
        tracker.trackSelected(restored[index], source)
        publish()
    }

    // ───────────── Служебное ─────────────

    /** Сервис нужен для уведомления/экрана блокировки: привязываемся к нему MediaController-ом. */
    private fun ensureService() {
        if (binder?.isConnected == true) return
        if (controllerFuture != null) return // подключение уже идёт
        runCatching {
            val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
            val future = MediaController.Builder(context, token).buildAsync()
            controllerFuture = future
            future.addListener({
                val c = runCatching { future.get() }.getOrNull()
                if (controllerFuture === future) {
                    binder = c
                    if (c == null) controllerFuture = null
                } else c?.release()
            }, mainHandler::post)
        }
    }

    private fun releaseController() {
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        binder = null
    }

    private inline fun onMain(crossinline block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post { block() }
    }

    /** ForwardingPlayer: перехватывает «следующий/предыдущий» от внешних контроллеров и защищает зеркало очереди. */
    private inner class SessionPlayer(p: Player) : ForwardingPlayer(p) {
        /** Пока ищется песня, сессия не открывает клип: по кнопке «играть» media3 сначала зовёт prepare. */
        override fun prepare() { if (songWaiting == null) super.prepare() }

        override fun seekToNext() = next()
        override fun seekToNextMediaItem() = next()
        override fun seekToPrevious() = previous()
        override fun seekToPreviousMediaItem() = previous()
        override fun hasNextMediaItem(): Boolean = waveMode || super.hasNextMediaItem()

        override fun getAvailableCommands(): Player.Commands = super.getAvailableCommands().buildUpon().apply {
            addAll(Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
            if (waveMode) addAll(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
        }.build()

        override fun isCommandAvailable(command: Int): Boolean = availableCommands.contains(command)

        /** Сессия при возобновлении по кнопке гарнитуры подставляет очередь, которую мы же и отдали. */
        override fun setMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long) {
            val sameQueue = mediaItems.size == tracks.size && mediaItems.indices.all { mediaItems[it].mediaId == tracks[it].videoId }
            if (sameQueue && mediaItems.isNotEmpty()) {
                if (startIndex in tracks.indices) player.seekTo(startIndex, if (startPositionMs == C.TIME_UNSET) 0L else startPositionMs)
                if (player.playbackState == Player.STATE_IDLE) prepare()
            }
            // Чужие очереди игнорируем: очередь меняют только методы PlayerController.
        }

        override fun setMediaItems(mediaItems: MutableList<MediaItem>, resetPosition: Boolean) =
            setMediaItems(mediaItems, 0, 0L)
        override fun setMediaItems(mediaItems: MutableList<MediaItem>) = setMediaItems(mediaItems, 0, 0L)
        override fun setMediaItem(mediaItem: MediaItem) = setMediaItems(mutableListOf(mediaItem), 0, 0L)
        override fun setMediaItem(mediaItem: MediaItem, startPositionMs: Long) = setMediaItems(mutableListOf(mediaItem), 0, startPositionMs)
        override fun setMediaItem(mediaItem: MediaItem, resetPosition: Boolean) = setMediaItems(mutableListOf(mediaItem), 0, 0L)
        override fun addMediaItem(mediaItem: MediaItem) {}
        override fun addMediaItem(index: Int, mediaItem: MediaItem) {}
        override fun addMediaItems(mediaItems: MutableList<MediaItem>) {}
        override fun addMediaItems(index: Int, mediaItems: MutableList<MediaItem>) {}
        override fun removeMediaItem(index: Int) {}
        override fun removeMediaItems(fromIndex: Int, toIndex: Int) {}
        override fun clearMediaItems() {}
        override fun moveMediaItem(currentIndex: Int, newIndex: Int) {}
        override fun moveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int) {}
        override fun replaceMediaItem(index: Int, mediaItem: MediaItem) {}
        override fun replaceMediaItems(fromIndex: Int, toIndex: Int, mediaItems: MutableList<MediaItem>) {}
    }

    companion object {
        private const val TAG = "PlayerController"
        const val ACTION_LIKE = "com.volna.music.action.LIKE"
        const val ACTION_DISLIKE = "com.volna.music.action.DISLIKE"
        private const val TICK_MS = 250L
        private const val PERSIST_EVERY_TICKS = 40 // ≈ раз в 10 с
        private const val PREVIOUS_RESTART_THRESHOLD_MS = 3_000L
        private const val WAVE_HISTORY_LIMIT = 30
        private const val MAX_CONSECUTIVE_ERRORS = 5
        private const val MAX_QUEUED_SKIPS = 5
    }
}

/** Стандартные рендереры, но аудио-синк с проходным процессором уровней (для экрана «Волна»), без Visualizer. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun levelsRenderersFactory(context: Context, processor: LevelsAudioProcessor, tap: AudioTrackTap) =
    object : androidx.media3.exoplayer.DefaultRenderersFactory(context) {
        init { setEnableDecoderFallback(true) } // первый декодер не поднялся → пробуем следующий (в т.ч. программный для Opus)

        override fun buildAudioSink(
            context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean,
        ): androidx.media3.exoplayer.audio.AudioSink =
            androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioOutputPlaybackParameters(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(processor))
                .setAudioTrackProvider(tap.provider()) // только запоминает AudioTrack для определения маршрута вывода
                .build()
    }
