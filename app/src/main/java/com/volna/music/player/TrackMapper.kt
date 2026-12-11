package com.volna.music.player

import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.volna.music.domain.model.Track
import com.volna.music.player.source.VolnaDataSpecResolver

/** Track → MediaItem с адресом `volna://<videoId>`; обратное отображение держит контроллер (по индексу очереди). */
internal object TrackMapper {
    fun toMediaItem(track: Track): MediaItem = MediaItem.Builder()
        .setMediaId(track.videoId)
        .setUri(VolnaDataSpecResolver.uriFor(track.videoId))
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(track.title)
                .setArtist(track.artistsText.ifEmpty { null })
                .setAlbumTitle(track.album?.title?.ifEmpty { null })
                .setArtworkUri(track.thumbnailUrl?.toUri())
                .setIsPlayable(true)
                .setIsBrowsable(false)
                .build(),
        )
        .build()
}
