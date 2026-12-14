package com.volna.music.player.source

import androidx.media3.common.Timeline
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl

/**
 * LoadControl с буфером вперёд, ограниченным ПО ВРЕМЕНИ и динамически (см. [BufferPolicy]):
 *  - мобильная сеть при «Экономии трафика» — максимум 15 с, Wi-Fi (или экономия выкл.) — ~45 с;
 *  - в волне первые ~12 с трека — минимальный буфер (трек часто пропускают);
 *  - следующий трек подгружается не больше чем на несколько секунд вперёд (для мгновенного старта/кроссфейда).
 * Лимиты читаются при каждом решении ([mode], [waveActive]) — переключение сети действует сразу.
 * Остальное (аллокатор, условия старта воспроизведения) делегируется [DefaultLoadControl].
 */
class VolnaLoadControl(
    private val mode: () -> BufferPolicy.Mode,
    private val waveActive: () -> Boolean = { false },
    private val delegate: DefaultLoadControl = defaultDelegate(),
) : LoadControl {

    override fun onPrepared(playerId: PlayerId) = delegate.onPrepared(playerId)

    override fun onTracksSelected(parameters: LoadControl.Parameters, trackGroups: TrackGroupArray, trackSelections: Array<ExoTrackSelection>) =
        delegate.onTracksSelected(parameters, trackGroups, trackSelections)

    override fun onTracksSelected(
        playerId: PlayerId, timeline: Timeline, mediaPeriodId: MediaSource.MediaPeriodId,
        renderers: Array<Renderer>, trackGroups: TrackGroupArray, trackSelections: Array<ExoTrackSelection>,
    ) = delegate.onTracksSelected(playerId, timeline, mediaPeriodId, renderers, trackGroups, trackSelections)

    override fun onStopped(playerId: PlayerId) = delegate.onStopped(playerId)
    override fun onReleased(playerId: PlayerId) = delegate.onReleased(playerId)
    override fun getAllocator(playerId: PlayerId): Allocator = delegate.getAllocator(playerId)
    override fun getBackBufferDurationUs(playerId: PlayerId): Long = delegate.getBackBufferDurationUs(playerId)
    override fun retainBackBufferFromKeyframe(playerId: PlayerId): Boolean = delegate.retainBackBufferFromKeyframe(playerId)
    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean = delegate.shouldStartPlayback(parameters)
    /** Предзагрузка следующего трека (PreloadConfiguration) ограничена нашей политикой, а не 60 с делегата. */
    override fun shouldContinuePreloading(playerId: PlayerId, timeline: Timeline, mediaPeriodId: MediaSource.MediaPeriodId, bufferedDurationUs: Long): Boolean =
        bufferedDurationUs < BufferPolicy.toUs(BufferPolicy.nextPreloadMs(mode()))

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        // Делегат намеренно НЕ вызывается: его isLoading/гистерезис нужен только его собственному shouldContinueLoading,
        // а shouldStartPlayback/аллокатор от него не зависят.
        val m = mode()
        val posUs = parameters.playbackPositionUs
        val bufferedUs = parameters.bufferedDurationUs
        // Опустели посреди трека: догружаем минимум для возобновления, не глядя на лимит.
        if (parameters.rebuffering && bufferedUs < BufferPolicy.toUs(BufferPolicy.BUFFER_FOR_REBUFFER_MS)) return true
        if (posUs < 0) {
            // Грузится период ещё не играющего трека: playbackPositionUs < 0 — сколько осталось до его начала,
            // а bufferedDurationUs считает и остаток текущего. Ограничиваем именно подгруженное у следующего.
            return bufferedUs + posUs < BufferPolicy.toUs(BufferPolicy.nextPreloadMs(m))
        }
        val early = waveActive() && posUs < BufferPolicy.toUs(BufferPolicy.WAVE_EARLY_WINDOW_MS)
        return bufferedUs < BufferPolicy.toUs(BufferPolicy.maxBufferMs(m, early))
    }

    companion object {
        fun defaultDelegate(): DefaultLoadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 30_000,
                /* maxBufferMs = */ 60_000,
                BufferPolicy.BUFFER_FOR_PLAYBACK_MS.toInt(),
                BufferPolicy.BUFFER_FOR_REBUFFER_MS.toInt(),
            )
            .build()
    }
}
