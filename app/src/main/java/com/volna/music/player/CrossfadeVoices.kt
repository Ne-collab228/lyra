package com.volna.music.player

import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

internal const val CF_TAG = "Crossfade"
internal const val SYNC_TOLERANCE_MS = 100L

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
    }

    private fun p(): ExoPlayer = player ?: create().also { it.addListener(listener); DiagLog.attach(it, "ghost"); player = it }

    /** Подготовить призрак на [item] с позиции [positionMs] (громкость 0, на паузе). Повторный вызов для того же трека — no-op. */
    fun warm(item: MediaItem, positionMs: Long) {
        if (warmedId == item.mediaId && error == null) return
        if (failedId == item.mediaId) return
        warmedId = item.mediaId
        error = null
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
     * Запуск уходящего голоса. Если он уже играет (запущен заранее, пока основной ещё звучал) — не трогаем:
     * повторный seek дал бы паузу. Перемотка только при расхождении > [SYNC_TOLERANCE_MS].
     */
    fun start(positionMs: Long) {
        val pl = p()
        val target = positionMs.coerceAtLeast(0)
        DiagLog.d(CF_TAG, "ghost: start с ${target}мс (сейчас ${pl.currentPosition}мс, играет=${pl.isPlaying})")
        if (!pl.isPlaying || kotlin.math.abs(pl.currentPosition - target) > SYNC_TOLERANCE_MS) pl.seekTo(target)
        pl.volume = 1f
        pl.play()
    }

    /** Реально звучит и позиция сдвинулась с [fromMs] (не застрял на буферизации после seek). */
    fun isAudible(fromMs: Long): Boolean = isPlaying && positionMs > fromMs

    fun seekTo(positionMs: Long) { player?.seekTo(positionMs.coerceAtLeast(0)) }

    fun setVolume(v: Float) { player?.volume = v }
    fun pause() { player?.pause() }
    fun resume() { player?.play() }

    /** Остановить и освободить буферы (плеер остаётся для следующего перехода). */
    fun stop() {
        warmedId = null
        failedId = null
        player?.apply { stop(); clearMediaItems() }
    }

    fun release() {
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
