package com.volna.music.player

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

/**
 * Уходящий голос кроссфейда: второй ExoPlayer («призрак»). Заранее прогревается на тот же трек и позицию,
 * где начнётся переход, поэтому в момент старта играет без буферизации. Без аудио-фокуса: им владеет основной плеер.
 */
internal class GhostVoice(private val create: () -> ExoPlayer) {
    private var player: ExoPlayer? = null
    private var warmedId: String? = null

    private fun p(): ExoPlayer = player ?: create().also { player = it }

    fun warm(item: MediaItem, positionMs: Long) {
        if (warmedId == item.mediaId) return
        warmedId = item.mediaId
        p().apply {
            volume = 0f
            playWhenReady = false
            setMediaItem(item, positionMs.coerceAtLeast(0))
            prepare()
        }
    }

    fun isWarm(mediaId: String?): Boolean =
        mediaId != null && warmedId == mediaId && player?.playbackState == Player.STATE_READY

    fun start(positionMs: Long) {
        p().apply { seekTo(positionMs.coerceAtLeast(0)); volume = 1f; play() }
    }

    fun setVolume(v: Float) { player?.volume = v }
    fun pause() { player?.pause() }
    fun resume() { player?.play() }

    /** Остановить и освободить буферы (плеер остаётся для следующего перехода). */
    fun stop() {
        warmedId = null
        player?.apply { stop(); clearMediaItems() }
    }

    fun release() {
        warmedId = null
        player?.release()
        player = null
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
