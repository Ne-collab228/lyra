package com.volna.music.player.clip

import android.os.Looper
import android.util.Log
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.Clock
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.MediaSource
import com.volna.music.domain.ClipCheck
import com.volna.music.domain.ClipResolver
import com.volna.music.domain.ClipStream
import com.volna.music.domain.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** Звук, за которым следует картинка. Читается только на главном потоке. */
interface ClipAudio {
    val audioPositionMs: Long
    /** Звук действительно идёт: не пауза и не буферизация. */
    val audioAdvancing: Boolean
    /** Сколько звука уже загружено впереди. */
    val audioBufferedAheadMs: Long
    /** Трек загружен до конца: канал звуку больше не нужен. */
    val audioFullyBuffered: Boolean
}

/** Как создавать видеоплеер и источник клипа (в тестах — поддельные). */
internal interface ClipEngine {
    /** Видеоплеер без звука; [holdLoading] — сейчас канал нужен звуку, видео не качает. Читается с потока плеера. */
    fun createPlayer(holdLoading: () -> Boolean): ExoPlayer
    fun mediaSource(stream: ClipStream): MediaSource
}

/** Куда выводить картинку (TextureView на экране). */
internal interface ClipOutput {
    fun bind(player: Player)
    fun unbind(player: Player)
}

internal data class ClipVideoSize(val width: Int, val height: Int, val pixelRatio: Float = 1f)

/** Что не получилось. Живёт до конца процесса, а не экрана: слабый телефон не должен проходить это заново. */
@Singleton
class ClipHealth @Inject constructor() {
    private val broken = HashSet<String>()
    private val weak = HashSet<String>()

    /** Клип этого трека больше не пробуем; после [MAX_WEAK_TRACKS] треков, не потянутых телефоном, — никакой. */
    fun blocked(trackId: String) = weak.size >= MAX_WEAK_TRACKS || trackId in weak || trackId in broken

    /** Файл клипа не разбирается. */
    fun brokenStream(trackId: String) { broken += trackId }

    /** Декодер не справился или теряются кадры. */
    fun tooHeavy(trackId: String) { weak += trackId }

    companion object {
        const val MAX_WEAK_TRACKS = 3
    }
}

/**
 * Клип играющего трека на фоне: отдельный ExoPlayer только с видеодорожкой. Не связан с MediaSession,
 * уведомлением, кроссфейдом и статистикой — он лишь читает позицию звука. Плеер есть только пока клип
 * можно показывать ([ClipConditions.allowed]); любая неудача молча возвращает градиент.
 * Все вызовы — на главном потоке ([looper]).
 */
internal class ClipController(
    private val resolver: ClipResolver,
    private val audio: ClipAudio,
    private val engine: ClipEngine,
    private val scope: CoroutineScope,
    private val clock: Clock,
    looper: Looper,
    private val wallClockMs: () -> Long = System::currentTimeMillis,
    private val health: ClipHealth = ClipHealth(),
) {
    private val handler = clock.createHandler(looper, null)

    private val _visible = MutableStateFlow(false)
    /** Показывать видео вместо градиента: есть кадр этого трека и место клипа совпадает с песней. */
    val visible: StateFlow<Boolean> = _visible.asStateFlow()
    private val _active = MutableStateFlow(false)
    /** Есть видеоплеер: экрану нужен TextureView (без него первого кадра не будет). */
    val active: StateFlow<Boolean> = _active.asStateFlow()
    private val _videoSize = MutableStateFlow(ClipVideoSize(16, 9))
    val videoSize: StateFlow<ClipVideoSize> = _videoSize.asStateFlow()

    internal var conditions = ClipConditions()
        private set
    private var track: Track? = null
    private var buffering = false
    /** Канал сейчас нужен звуку: видео не открываем и не догружаем. */
    @Volatile private var loadingHeld = false
    /** Остановленные плееры, ждущие освобождения. */
    private val retired = ArrayList<ExoPlayer>()
    private var released = false

    private var resolvedFor: String? = null
    private var stream: ClipStream? = null
    private var resolving: String? = null
    private var resolveJob: Job? = null

    /** Сравнение звука неточного клипа с песней: раз на включение трека. */
    private var alignJob: Job? = null
    private var alignTried = false
    /** Ждём сравнение, прежде чем открыть клип: не дольше [ALIGN_WAIT_MS]. */
    private var alignHold = false
    private val alignWaited = Runnable { alignHold = false; update() }

    internal var player: ExoPlayer? = null
        private set
    private var playerFor: String? = null
    /** Трек, клип которого уже показывали: после возврата на экран кадр нужен и на паузе. */
    private var openedFor: String? = null
    private var output: ClipOutput? = null

    private var firstFrame = false
    private var inGap = false
    private var aligning = false
    private var correcting = false
    private var leadMs = INITIAL_LEAD_MS
    private var seekIssuedAt: Long? = null
    private var lastSeekAt = 0L
    private var rebuffers = 0
    private val drops = DropWatch()

    /** Поток клипа подвёл (сеть, формат): молчим до смены трека или сети. */
    private var failedFor: String? = null
    private var refreshedFor: String? = null

    private var tickScheduled = false
    private val tick = Runnable { tickScheduled = false; update() }
    private val resolveNow = Runnable { startResolve() }
    private val updateSoon = Runnable { update() }

    fun setConditions(transform: (ClipConditions) -> ClipConditions) {
        val old = conditions
        conditions = transform(old)
        if (conditions == old) return
        if (conditions.online != old.online || conditions.wifi != old.wifi) failedFor = null
        update()
    }

    /** Состояние звука изменилось (трек, пауза, перемотка…). */
    fun onAudio(current: Track?, isBuffering: Boolean) {
        buffering = isBuffering
        if (current?.videoId != track?.videoId) {
            closePlayer()
            cancelResolve()
            cancelAlign()
            resolvedFor = null
            stream = null
            failedFor = null
            refreshedFor = null
            openedFor = null
            rebuffers = 0
            alignTried = false
        }
        track = current
        update()
    }

    fun attach(target: ClipOutput) {
        output = target
        player?.let(target::bind)
    }

    fun detach(target: ClipOutput) {
        if (output !== target) return
        player?.let(target::unbind)
        output = null
    }

    fun release() {
        released = true
        cancelResolve()
        cancelAlign()
        closePlayer()
        retired.toList().forEach(::dispose)
        handler.removeCallbacks(tick)
        handler.removeCallbacks(updateSoon)
        output = null
    }

    // ───────────── Поиск клипа ─────────────

    private fun resolve(id: String) {
        if (resolving == id) return
        cancelResolve()
        resolving = id
        // небольшая задержка: пролистанные треки не ищем, а звук успевает начаться первым
        handler.postDelayed(resolveNow, RESOLVE_DELAY_MS)
    }

    private fun startResolve() {
        val t = track ?: return
        if (resolving != t.videoId) return
        resolveJob = scope.launch {
            // кэш ответов у самого ClipResolver; неудачу не повторяем до следующего включения трека
            val found = try {
                resolver.clip(t)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "поиск клипа не удался: ${e.javaClass.simpleName}")
                null
            }
            if (track?.videoId != t.videoId) return@launch
            resolving = null
            resolvedFor = t.videoId
            stream = found
            update()
        }
    }

    private fun align(t: Track, s: ClipStream) {
        alignTried = true
        // кому без проверки нельзя, тот и так не откроется до ответа
        alignHold = player == null && !s.needsCheck
        if (alignHold) handler.postDelayed(alignWaited, ALIGN_WAIT_MS)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val result = try {
                resolver.align(t, s)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (s.needsCheck) ClipCheck.Hide("проверка не удалась") else ClipCheck.Show(s)
            }
            if (track?.videoId != t.videoId) return@launch
            alignJob = null
            alignHold = false
            handler.removeCallbacks(alignWaited)
            val current = stream
            if (current != null && current.clipVideoId == s.clipVideoId) stream = when (result) {
                is ClipCheck.Show -> result.stream.let {
                    // ждавшему проверки клип ещё не открыт и может смениться целиком; открытому — только карта
                    // времени: ссылка за это время могла обновиться
                    if (s.needsCheck) it.copy(needsCheck = false)
                    else current.copy(segments = it.segments, loose = it.loose, audioSync = it.audioSync)
                }
                is ClipCheck.Hide -> null
            }
            handler.removeCallbacks(updateSoon)
            handler.post(updateSoon)
        }
        alignJob = job
        job.start()
    }

    /** Прерванное сравнение начнётся заново, когда клип снова можно будет показать. */
    private fun cancelAlign() {
        handler.removeCallbacks(alignWaited)
        alignHold = false
        if (alignJob != null) alignTried = false
        alignJob?.cancel()
        alignJob = null
    }

    private fun expired(s: ClipStream) = s.expiresAtMs > 0 && s.expiresAtMs - EXPIRY_MARGIN_MS <= wallClockMs()

    /** Ссылка больше не годится: следующий поиск получит новую. */
    private fun forget(id: String) {
        resolver.invalidate(id)
        resolvedFor = null
        stream = null
    }

    private fun cancelResolve() {
        handler.removeCallbacks(resolveNow)
        resolveJob?.cancel()
        resolveJob = null
        resolving = null
    }

    // ───────────── Воспроизведение ─────────────

    private fun update() {
        if (released) return
        // на мобильной сети видео ждёт, пока у звука есть запас; на Wi-Fi — только пока звук не буферизуется
        loadingHeld = buffering ||
            (!conditions.wifi && !audio.audioFullyBuffered && audio.audioBufferedAheadMs < MOBILE_AUDIO_RESERVE_MS)
        val t = track
        if (t == null || !conditions.allowed || health.blocked(t.videoId) || failedFor == t.videoId) {
            cancelResolve()
            cancelAlign()
            closePlayer()
            return
        }
        if (resolvedFor != t.videoId) {
            // восстановленную на паузе очередь не ищем: запрос нужен, только когда трек действительно слушают
            if (audio.audioAdvancing || openedFor == t.videoId) resolve(t.videoId)
            return
        }
        val s = stream ?: return // клипа нет
        // звук клипа качаем, только когда канал свободен от звука песни
        val unchecked = s.loose && !alignTried || s.needsCheck && alignJob == null
        if (unchecked && !loadingHeld && (audio.audioAdvancing || openedFor == t.videoId)) align(t, s)
        sync(t.videoId, stream ?: return)
        if (!tickScheduled && stream != null) {
            tickScheduled = true
            handler.postDelayed(tick, if (audio.audioAdvancing) TICK_MS else IDLE_TICK_MS)
        }
    }

    private fun sync(id: String, s: ClipStream) {
        val target = s.clipPositionMs(audio.audioPositionMs)
        val advancing = audio.audioAdvancing
        val p = player
        if (p == null) {
            // пока звук ни разу не пошёл, ничего не качаем (восстановленная на паузе очередь)
            if (target == null || (!advancing && openedFor != id) || loadingHeld || alignHold || s.needsCheck) return
            if (expired(s) && refreshedFor != id) { // ссылку берём заново до того, как она откажет; только раз
                refreshedFor = id
                forget(id)
                update()
            } else open(id, s, target)
            return
        }
        if (target == null) { // вступление/вставка, которой в клипе нет, или клип кончился раньше песни
            inGap = true
            firstFrame = false
            p.playWhenReady = false
            publish()
            return
        }
        // Пока загрузку держим, а буфера нет, видео не «играет»: иначе ExoPlayer через 4 с сочтёт, что завис
        val play = advancing && !(loadingHeld && p.playbackState != Player.STATE_READY)
        if (inGap) {
            inGap = false
            seek(p, target + if (advancing) leadMs else 0L)
            p.playWhenReady = play
            return
        }
        if (p.playbackState == Player.STATE_ENDED) {
            val end = p.duration
            if (end > 0 && target < end - ClipSync.SEEK_MS) { // клип по кругу, повтор трека или перемотка назад
                seek(p, target) // последний кадр остаётся на экране: без мелькания градиента и обложки
                p.playWhenReady = play
            } else if (end <= 0 || target > end + ClipSync.SEEK_MS) firstFrame = false // клип кончился раньше песни
            publish()
            return
        }
        if (p.playbackState != Player.STATE_READY) {
            p.playWhenReady = play
            return
        }
        val now = clock.elapsedRealtime()
        val drift = p.currentPosition - target
        when (val plan = ClipSync.plan(drift, advancing, now - lastSeekAt, correcting, aligning)) {
            ClipSync.Plan.Seek -> {
                seek(p, target + if (advancing) leadMs else 0L)
                p.playWhenReady = advancing
            }
            ClipSync.Plan.Hold -> {
                setSpeed(p, 1f)
                p.playWhenReady = false
            }
            is ClipSync.Plan.Play -> {
                aligning = false
                correcting = plan.speed != 1f
                setSpeed(p, plan.speed)
                p.playWhenReady = advancing
            }
        }
        publish()
    }

    private fun open(id: String, s: ClipStream, target: Long) {
        val p = engine.createPlayer { loadingHeld }
        player = p
        playerFor = id
        openedFor = id
        firstFrame = false
        inGap = false
        aligning = true
        correcting = false
        drops.reset()
        if (s.width > 0 && s.height > 0) _videoSize.value = ClipVideoSize(s.width, s.height)
        p.addListener(listener)
        p.addAnalyticsListener(analytics)
        output?.bind(p)
        _active.value = true
        val now = clock.elapsedRealtime()
        seekIssuedAt = now
        lastSeekAt = now
        p.setMediaSource(engine.mediaSource(s), (target + if (audio.audioAdvancing) leadMs else 0L).coerceAtLeast(0))
        p.playWhenReady = audio.audioAdvancing
        p.prepare()
    }

    private fun seek(p: ExoPlayer, positionMs: Long) {
        val now = clock.elapsedRealtime()
        seekIssuedAt = now
        lastSeekAt = now
        aligning = true
        correcting = false
        setSpeed(p, 1f)
        p.seekTo(positionMs.coerceAtLeast(0))
    }

    private fun setSpeed(p: ExoPlayer, speed: Float) {
        if (p.playbackParameters.speed != speed) p.playbackParameters = PlaybackParameters(speed)
    }

    private fun closePlayer() {
        handler.removeCallbacks(tick)
        tickScheduled = false
        val p = player
        player = null
        playerFor = null
        firstFrame = false
        inGap = false
        publish()
        _active.value = false
        if (p != null) {
            p.removeListener(listener)
            p.removeAnalyticsListener(analytics)
            // stop() не ждёт: декодер и сеть останавливаются на потоке плеера. release() ждёт этот поток и держал бы
            // главный на десятки мс посреди кроссфейда (шаги громкости), поэтому — когда тот уже свободен.
            p.stop()
            retired += p
            handler.postDelayed({ dispose(p) }, RELEASE_DELAY_MS)
        }
    }

    private fun dispose(p: ExoPlayer) {
        if (retired.remove(p)) p.release()
    }

    private fun publish() {
        _visible.value = player != null && firstFrame && !inGap
    }

    private val listener = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            firstFrame = true
            publish()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val now = clock.elapsedRealtime()
            if (playbackState == Player.STATE_READY) {
                // сколько занял старт/перемотка — настолько вперёд целимся в следующий раз
                seekIssuedAt?.let { leadMs = (now - it).coerceIn(0, MAX_LEAD_MS) }
                seekIssuedAt = null
                handler.removeCallbacks(updateSoon)
                handler.post(updateSoon)
            } else if (playbackState == Player.STATE_BUFFERING) {
                handler.removeCallbacks(updateSoon)
                handler.post(updateSoon)
                // сеть не тянет видео: лучше градиент, чем бесконечные остановки и лишний трафик.
                // Остановки, пока сами держим загрузку ради звука, не в счёт
                if (firstFrame && !loadingHeld && seekIssuedAt == null && now - lastSeekAt > SETTLE_MS && ++rebuffers >= MAX_REBUFFERS) {
                    handler.post { playerFor?.let { failedFor = it }; update() }
                }
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                _videoSize.value = ClipVideoSize(videoSize.width, videoSize.height, videoSize.pixelWidthHeightRatio)
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val failed = playerFor ?: return
            // освобождать плеер из его же колбэка не стоит — после него
            handler.post { if (playerFor == failed) onError(failed, error) }
        }
    }

    private fun onError(id: String, error: PlaybackException) {
        // адрес потока в журнал не попадает: только код ошибки
        Log.w(TAG, "клип выключен для $id: ${error.errorCodeName}")
        closePlayer()
        val code = generateSequence<Throwable>(error) { it.cause }
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
        when {
            (code == 403 || code == 410) && refreshedFor != id -> {
                refreshedFor = id
                forget(id)
            }
            // коды 3xxx — разбор файла, 4xxx — декодер: повторять бессмысленно. Отобранный системой декодер — не в счёт
            error.errorCode in 3000..3999 -> health.brokenStream(id)
            error.errorCode in 4000..4999 && error.errorCode != PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED ->
                health.tooHeavy(id)
            else -> failedFor = id
        }
        update()
    }

    private val analytics = object : AnalyticsListener {
        override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) =
            onDroppedFrames(droppedFrames)
    }

    internal fun onDroppedFrames(count: Int) {
        val id = playerFor ?: return
        val now = clock.elapsedRealtime()
        if (!drops.add(now, count, now - lastSeekAt)) return
        Log.w(TAG, "клип выключен для $id: теряются кадры")
        health.tooHeavy(id)
        handler.post(updateSoon)
    }

    companion object {
        private const val TAG = "Clip"
        const val TICK_MS = 250L
        const val IDLE_TICK_MS = 1_000L
        const val RESOLVE_DELAY_MS = 700L
        private const val INITIAL_LEAD_MS = 500L
        private const val MAX_LEAD_MS = 2_000L
        private const val SETTLE_MS = 2_000L
        private const val EXPIRY_MARGIN_MS = 60_000L
        const val ALIGN_WAIT_MS = 2_500L
        const val MAX_REBUFFERS = 4
        /** Запас звука, при котором на мобильной сети можно качать видео. */
        const val MOBILE_AUDIO_RESERVE_MS = 10_000L
        private const val RELEASE_DELAY_MS = 1_000L
    }
}
