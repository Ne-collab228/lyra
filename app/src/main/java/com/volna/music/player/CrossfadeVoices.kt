package com.volna.music.player

import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

internal const val CF_TAG = "Crossfade"
internal const val SYNC_TOLERANCE_MS = 100L
/** На сколько призрак должен продвинуться по своим часам после старта, чтобы считать его звучащим. */
internal const val AUDIBLE_ADVANCE_MS = 180L

/**
 * Уходящий голос кроссфейда: второй ExoPlayer («призрак»). Заранее прогревается на тот же трек и позицию,
 * где начнётся переход, поэтому в момент старта играет без буферизации. Без аудио-фокуса: им владеет основной плеер.
 * Плеер создаёт [create] — в приложении с теми же MediaSource/DataSource-фабриками, что у основного.
 */
internal class GhostVoice(private val create: () -> ExoPlayer) {
    private var player: ExoPlayer? = null
    private var warmedId: String? = null
    /** Трек, на котором прогрев провалился: до смены трека (или [stop]) заново не пробуем — иначе setMediaItem/prepare каждые 250 мс. */
    private var failedId: String? = null

    /** [start] уже вызывался для текущего прогрева: повторно такого призрака не перематываем никогда. */
    var started = false
        private set
    /** Позиция призрака, когда он впервые реально заиграл после [start] (isPlaying), -1 — ещё нет. */
    private var playingFromPos = -1L

    /** Последняя ошибка призрака (после неё он не считается прогретым до следующего [warm]). */
    var error: PlaybackException? = null
        private set

    private val listener = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
            DiagLog.w(CF_TAG, "ghost: ошибка ${error.errorCodeName}: ${error.message}", error)
            this@GhostVoice.error = error
            failedId = warmedId
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            DiagLog.d(CF_TAG, "ghost: состояние=${stateName(playbackState)} pos=${player?.currentPosition}")
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val pl = player ?: return
            // Точка отсчёта «звучит»: позиция призрака в момент, когда он ПЕРВЫЙ раз реально заиграл после старта.
            if (isPlaying && started && playingFromPos < 0) {
                playingFromPos = pl.currentPosition
                DiagLog.d(CF_TAG, "ghost: заиграл с ${playingFromPos}мс")
            }
        }
    }

    private fun p(): ExoPlayer = player ?: create().also { it.addListener(listener); DiagLog.attach(it, "ghost"); player = it }

    /** Подготовить призрак на [item] с позиции [positionMs] (громкость 0, на паузе). Повторный вызов для того же трека — no-op. */
    fun warm(item: MediaItem, positionMs: Long) {
        if (warmedId == item.mediaId && error == null) return
        if (failedId == item.mediaId) return
        warmedId = item.mediaId
        error = null
        started = false
        playingFromPos = -1
        DiagLog.d(CF_TAG, "ghost: warm ${item.mediaId} с ${positionMs}мс")
        p().apply {
            volume = 0f
            playWhenReady = false
            setMediaItem(item, positionMs.coerceAtLeast(0))
            prepare()
        }
    }

    fun isWarm(mediaId: String?): Boolean =
        mediaId != null && warmedId == mediaId && error == null && player?.playbackState == Player.STATE_READY

    /** Позиция/громкость призрака — для логов и тестов. */
    val positionMs: Long get() = player?.currentPosition ?: 0L
    val isPlaying: Boolean get() = player?.isPlaying == true

    /**
     * Запуск уходящего голоса с громкостью [volume]. Первый запуск после прогрева: при расхождении > [SYNC_TOLERANCE_MS]
     * позиция подгоняется одной перемоткой (причина — в журнале). Уже запущенный призрак НЕ перематывается и
     * громкость ему не трогается (проверяем [started]/playWhenReady, а не isPlaying: тот false во время буферизации,
     * и повторная перемотка дала бы новую загрузку и тишину).
     */
    fun start(positionMs: Long, volume: Float = 1f, toleranceMs: Long = SYNC_TOLERANCE_MS) {
        val pl = p()
        val target = positionMs.coerceAtLeast(0)
        if (started) {
            DiagLog.d(CF_TAG, "ghost: уже запущен (pos=${pl.currentPosition}мс, playWhenReady=${pl.playWhenReady}, играет=${pl.isPlaying}) — без перемотки")
            if (!pl.playWhenReady) pl.play()
            return
        }
        started = true
        playingFromPos = -1
        val diff = kotlin.math.abs(pl.currentPosition - target)
        if (diff > toleranceMs) {
            DiagLog.d(CF_TAG, "ghost: SEEK при первом старте: причина=расхождение с целью ${diff}мс > ${toleranceMs}мс, ${pl.currentPosition}→${target}мс")
            pl.seekTo(target)
        } else DiagLog.d(CF_TAG, "ghost: старт с ${pl.currentPosition}мс без перемотки (цель ${target}мс)")
        pl.volume = volume
        pl.play()
    }

    /**
     * Призрак реально звучит: играет и по СОБСТВЕННЫМ часам продвинулся ≥ [AUDIBLE_ADVANCE_MS] с момента, когда заиграл
     * (позиция, а не isPlaying: тот бывает true сразу после READY, до реального вывода звука).
     */
    fun isAudible(): Boolean {
        val pl = player ?: return false
        return started && playingFromPos >= 0 && pl.isPlaying && pl.currentPosition - playingFromPos >= AUDIBLE_ADVANCE_MS
    }

    fun volumeNow(): Float = player?.volume ?: 0f
    fun setVolume(v: Float) { player?.volume = v }
    fun pause() { player?.pause() }
    fun resume() { player?.play() }

    /** Остановить и освободить буферы (плеер остаётся для следующего перехода). */
    fun stop() {
        started = false
        playingFromPos = -1
        warmedId = null
        failedId = null
        player?.apply { stop(); clearMediaItems() }
    }

    fun release() {
        started = false
        warmedId = null
        player?.run { removeListener(listener); release() }
        player = null
    }

    private fun stateName(s: Int) = when (s) {
        Player.STATE_IDLE -> "IDLE"
        Player.STATE_BUFFERING -> "BUFFERING"
        Player.STATE_READY -> "READY"
        Player.STATE_ENDED -> "ENDED"
        else -> "?$s"
    }
}

/** Голоса для [CrossfadeEngine]: уходящий — [GhostVoice], входящий — громкость основного плеера. */
internal class ExoVoices(private val ghost: GhostVoice, private val main: ExoPlayer) : CrossfadeEngine.Voices {
    override fun startOutgoing(positionMs: Long) = ghost.start(positionMs)
    override fun setOutgoingVolume(v: Float) = ghost.setVolume(v)
    override fun setIncomingVolume(v: Float) { main.volume = v }
    override fun pauseOutgoing() = ghost.pause()
    override fun resumeOutgoing() = ghost.resume()
    override fun stopOutgoing() = ghost.stop()
}
