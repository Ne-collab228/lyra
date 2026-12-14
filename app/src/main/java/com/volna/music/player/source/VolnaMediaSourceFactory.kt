package com.volna.music.player.source

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy

/**
 * MediaSource-фабрика основного плеера и «призрака» кроссфейда: только прогрессивные потоки (аудио по Range).
 * От DefaultMediaSourceFactory отличается тем, что задаёт [CHECK_INTERVAL_BYTES]: ExoPlayer спрашивает LoadControl
 * каждые столько байт (по умолчанию 1 МБ ≈ минута звука), а нам нужна секундная точность лимита буфера.
 */
class VolnaMediaSourceFactory(dataSourceFactory: DataSource.Factory) : MediaSource.Factory {
    private val delegate = ProgressiveMediaSource.Factory(dataSourceFactory)
        .setContinueLoadingCheckIntervalBytes(CHECK_INTERVAL_BYTES)
        .setLoadErrorHandlingPolicy(VolnaLoadErrorPolicy())

    override fun setDrmSessionManagerProvider(drmSessionManagerProvider: DrmSessionManagerProvider): MediaSource.Factory = apply {
        delegate.setDrmSessionManagerProvider(drmSessionManagerProvider)
    }

    override fun setLoadErrorHandlingPolicy(loadErrorHandlingPolicy: LoadErrorHandlingPolicy): MediaSource.Factory = apply {
        delegate.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
    }

    override fun getSupportedTypes(): IntArray = intArrayOf(C.CONTENT_TYPE_OTHER)

    override fun createMediaSource(mediaItem: MediaItem): MediaSource = delegate.createMediaSource(mediaItem)

    companion object {
        const val CHECK_INTERVAL_BYTES = 32 * 1024
    }
}
