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
import com.volna.music.domain.ClipResolver
import com.volna.music.domain.ClipStream
import com.volna.music.domain.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Звук, за которым следует картинка. Читается только на главном потоке. */
interface ClipAudio {
    val audioPositionMs: Long
    /** Звук действительно идёт: не пауза и не буферизация. */
    val audioAdvancing: Boolean
}

/** Как создавать видеоплеер и источник клипа (в тестах — поддельные). */
internal interface ClipEngine {
    /** Видеоплеер без звука; [audioStarved] — звук сейчас буферизуется, видео пока не качает. */
    fun createPlayer(audioStarved: () -> Boolean): ExoPlayer
    fun mediaSource(stream: ClipStream): MediaSource
}

/** Куда выводить картинку (TextureView на экране). */
internal interface ClipOutput {
    fun bind(player: Player)
    fun unbind(player: Player)
}

internal data class ClipVideoSize(val width: Int, val height: Int, val pixelRatio: Float = 1f)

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
    private var released = false

    private var resolvedFor: String? = null
    private var stream: ClipStream? = null
    private var resolving: String? = null
    private var resolveJob: Job? = null
    private val cache = object : LinkedHashMap<String, Found>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Found>?) = size > 24
    }

    private class Found(val stream: ClipStream?)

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

    /** Декодер не поднялся или телефон не тянет: этот клип до конца процесса не пробуем. */
    private val disabled = HashSet<String>()
    /** Сеть/поток подвели: молчим до смены трека или сети. */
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
            resolvedFor = null
            stream = null
            failedFor = null
            refreshedFor = null
            openedFor = null
            rebuffers = 0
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
        closePlayer()
        handler.removeCallbacks(tick)
        handler.removeCallbacks(updateSoon)
        output = null
    }

    // ───────────── Поиск клипа ─────────────

    private fun resolve(id: String) {
        val cached = cache[id]
        if (cached != null) {
            val s = cached.stream
            if (s == null || !expired(s)) {
                resolvedFor = id
                stream = s
                update()
                return
            }
            forget(id)
        }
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
            val found = try {
                Found(resolver.clip(t))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "поиск клипа не удался: ${e.javaClass.simpleName}")
                null
            }
            if (track?.videoId != t.videoId) return@launch
            resolving = null
            if (found == null) failedFor = t.videoId
            else {
                cache[t.videoId] = found
                resolvedFor = t.videoId
                stream = found.stream
            }
            update()
        }
    }

    private fun expired(s: ClipStream) = s.expiresAtMs > 0 && s.expiresAtMs - EXPIRY_MARGIN_MS <= wallClockMs()

    /** Ссылка больше не годится: следующий поиск получит новую. */
    private fun forget(id: String) {
        resolver.invalidate(id)
        cache.remove(id)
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
        val t = track
        if (t == null || !conditions.allowed || t.videoId in disabled || failedFor == t.videoId) {
            cancelResolve()
            closePlayer()
            return
        }
        if (resolvedFor != t.videoId) {
            // восстановленную на паузе очередь не ищем: запрос нужен, только когда трек действительно слушают
            if (audio.audioAdvancing || openedFor == t.videoId) resolve(t.videoId)
            return
        }
        val s = stream ?: return // клипа нет
        sync(t.videoId, s)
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
            if (target == null || (!advancing && openedFor != id)) return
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
        if (inGap) {
            inGap = false
            seek(p, target + if (advancing) leadMs else 0L)
            p.playWhenReady = advancing
            return
        }
        if (p.playbackState == Player.STATE_ENDED) {
            val end = p.duration
            if (end > 0 && target < end - ClipSync.SEEK_MS) { // повтор трека или перемотка назад
                firstFrame = false
                seek(p, target)
                p.playWhenReady = advancing
            } else firstFrame = false
            publish()
            return
        }
        if (p.playbackState != Player.STATE_READY) {
            p.playWhenReady = advancing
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
        val p = engine.createPlayer { buffering }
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
            p.release()
        }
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
            } else if (playbackState == Player.STATE_BUFFERING && firstFrame && seekIssuedAt == null && now - lastSeekAt > SETTLE_MS) {
                // сеть не тянет видео: лучше градиент, чем бесконечные остановки и лишний трафик
                if (++rebuffers >= MAX_REBUFFERS) handler.post { playerFor?.let { failedFor = it }; update() }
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
            // коды 4xxx — декодер, 3xxx — разбор файла: повторять бессмысленно
            error.errorCode in 3000..4999 -> disabled += id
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
        disabled += id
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
        const val MAX_REBUFFERS = 4
    }
}
