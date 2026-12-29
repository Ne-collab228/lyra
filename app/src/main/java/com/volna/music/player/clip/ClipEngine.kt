package com.volna.music.player.clip

import android.content.Context
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import com.volna.music.domain.ClipStream
import com.volna.music.domain.model.AudioQuality
import com.volna.music.player.source.ChunkedHttpDataSource
import com.volna.music.player.source.StreamTicket
import com.volna.music.player.source.VolnaLoadErrorPolicy
import okhttp3.Call

/** Кусок Range-запроса клипа: около десяти секунд 720p. */
internal const val CLIP_CHUNK_BYTES = 2L * 1024 * 1024

/** Настоящий видеоплеер клипа: только видеорендерер, сеть кусками, мимо кэша стриминга и диска. */
internal class ExoClipEngine(private val context: Context, private val client: Call.Factory) : ClipEngine {

    override fun createPlayer(holdLoading: () -> Boolean): ExoPlayer =
        ExoPlayer.Builder(context, videoOnlyRenderers(context))
            .setLooper(Looper.getMainLooper())
            .setLoadControl(ClipLoadControl(holdLoading))
            // фон не должен менять частоту обновления экрана
            .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
            .build()
            .also {
                it.trackSelectionParameters = it.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .build()
            }

    override fun mediaSource(stream: ClipStream): MediaSource =
        ProgressiveMediaSource.Factory(clipDataSourceFactory(client, stream))
            .setContinueLoadingCheckIntervalBytes(64 * 1024)
            .setLoadErrorHandlingPolicy(VolnaLoadErrorPolicy())
            .createMediaSource(MediaItem.fromUri(stream.url))
}

/**
 * Рендерер один — видео: нет ни AudioTrack, ни аудиофокуса. Декодер только аппаратный
 * (программный на слабом телефоне отнимал бы процессор у музыки); не поднялся — клипа просто нет.
 */
private fun videoOnlyRenderers(context: Context) = RenderersFactory { handler, videoEvents, _, _, _ ->
    val hardware = MediaCodecSelector { mime, secure, tunneling ->
        MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling).filter { !it.softwareOnly }
    }
    arrayOf<Renderer>(
        MediaCodecVideoRenderer.Builder(context)
            .setMediaCodecSelector(hardware)
            .setEventHandler(handler)
            .setEventListener(videoEvents)
            .setMaxDroppedFramesToNotify(15)
            .build(),
    )
}

/**
 * Range-куски с заголовками клипа (cookie и Authorization сюда не попадают). Без SimpleCache: видео остаётся
 * только в буфере в памяти. Ссылку здесь не обновляем: на 403/410 плеер клипа открывается заново с новой.
 */
internal fun clipDataSourceFactory(client: Call.Factory, stream: ClipStream): DataSource.Factory {
    // билет нужен источнику только ради полного размера файла
    val ticket = StreamTicket(stream.trackId, AudioQuality.NORMAL, stream.itag, stream.contentLength, CLIP_CHUNK_BYTES)
    return ResolvingDataSource.Factory(
        { ChunkedHttpDataSource(client, access = null) },
        { spec -> spec.withAdditionalHeaders(stream.requestHeaders).buildUpon().setCustomData(ticket).build() },
    )
}

/** Маленький буфер в памяти; пока канал нужен звуку, видео не начинает и не продолжает качать. */
internal class ClipLoadControl(
    private val holdLoading: () -> Boolean,
    private val delegate: DefaultLoadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            /* minBufferMs = */ 4_000,
            /* maxBufferMs = */ 8_000,
            /* bufferForPlaybackMs = */ 700,
            /* bufferForPlaybackAfterRebufferMs = */ 1_500,
        )
        .setTargetBufferBytes(10 * 1024 * 1024)
        .setPrioritizeTimeOverSizeThresholds(false)
        .build(),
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
    override fun getBackBufferDurationUs(playerId: PlayerId): Long = 0
    override fun retainBackBufferFromKeyframe(playerId: PlayerId): Boolean = false
    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean = delegate.shouldStartPlayback(parameters)
    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean =
        !holdLoading() && delegate.shouldContinueLoading(parameters)
    override fun shouldContinuePreloading(playerId: PlayerId, timeline: Timeline, mediaPeriodId: MediaSource.MediaPeriodId, bufferedDurationUs: Long): Boolean = false
}

/** Вывод в TextureView: он умеет прозрачность и живёт внутри обычной иерархии view под Compose. */
internal class TextureViewOutput(private val view: android.view.TextureView) : ClipOutput {
    override fun bind(player: Player) = player.setVideoTextureView(view)
    override fun unbind(player: Player) = player.clearVideoTextureView(view)
}
