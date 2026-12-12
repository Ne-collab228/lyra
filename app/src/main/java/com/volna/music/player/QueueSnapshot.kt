package com.volna.music.player

import com.volna.music.domain.QueueSource
import com.volna.music.domain.RepeatMode
import com.volna.music.domain.WaveActivity
import com.volna.music.domain.WaveCharacter
import com.volna.music.domain.WaveLanguage
import com.volna.music.domain.WaveMood
import com.volna.music.domain.WaveSeed
import com.volna.music.domain.WaveSettings
import com.volna.music.domain.model.AlbumRef
import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.LikeStatus
import com.volna.music.domain.model.Track
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** Сохранённая очередь для восстановления после перезапуска процесса. Модели domain не @Serializable, поэтому свои DTO. */
@Serializable
data class QueueSnapshot(
    val tracks: List<TrackDto> = emptyList(),
    val index: Int = 0,
    val positionMs: Long = 0,
    val shuffle: Boolean = false,
    val repeat: String = RepeatMode.OFF.name,
    val source: SourceDto? = null,
    val wave: WaveSettingsDto? = null,
) {
    fun toTracks(): List<Track> = tracks.map { it.toTrack() }
    fun toSource(): QueueSource? = source?.toSource()
    fun toWaveSettings(): WaveSettings = wave?.toSettings() ?: WaveSettings()
    fun toRepeat(): RepeatMode = runCatching { RepeatMode.valueOf(repeat) }.getOrDefault(RepeatMode.OFF)

    companion object {
        fun of(
            tracks: List<Track>, index: Int, positionMs: Long, shuffle: Boolean, repeat: RepeatMode,
            source: QueueSource?, wave: WaveSettings?,
        ) = QueueSnapshot(
            tracks.map(TrackDto::of), index, positionMs, shuffle, repeat.name,
            source?.let(SourceDto::of), wave?.let(WaveSettingsDto::of),
        )
    }
}

@Serializable
data class ArtistDto(val id: String? = null, val name: String)

@Serializable
data class TrackDto(
    val videoId: String,
    val title: String,
    val artists: List<ArtistDto> = emptyList(),
    val albumId: String? = null,
    val albumTitle: String? = null,
    val durationMs: Long? = null,
    val thumbnailUrl: String? = null,
    val isExplicit: Boolean = false,
    val isVideo: Boolean = false,
    val setVideoId: String? = null,
    val like: String = LikeStatus.NONE.name,
) {
    fun toTrack() = Track(
        videoId = videoId, title = title,
        artists = artists.map { ArtistRef(it.id, it.name) },
        album = albumId?.let { AlbumRef(it, albumTitle ?: "") },
        durationMs = durationMs, thumbnailUrl = thumbnailUrl, isExplicit = isExplicit, isVideo = isVideo,
        setVideoId = setVideoId,
        likeStatus = runCatching { LikeStatus.valueOf(like) }.getOrDefault(LikeStatus.NONE),
    )

    companion object {
        fun of(t: Track) = TrackDto(
            t.videoId, t.title, t.artists.map { ArtistDto(it.id, it.name) }, t.album?.id, t.album?.title,
            t.durationMs, t.thumbnailUrl, t.isExplicit, t.isVideo, t.setVideoId, t.likeStatus.name,
        )
    }
}

@Serializable
data class SourceDto(
    val kind: String,
    val id: String? = null,
    val seedKind: String? = null,
    val seedId: String? = null,
    val seedTitle: String? = null,
    val seedTrack: TrackDto? = null,
) {
    fun toSource(): QueueSource? = when (kind) {
        "wave" -> QueueSource.Wave(
            when (seedKind) {
                "track" -> seedTrack?.let { WaveSeed.ByTrack(it.toTrack()) } ?: WaveSeed.MyWave
                "artist" -> WaveSeed.ByArtist(seedId ?: "", seedTitle ?: "")
                "album" -> WaveSeed.ByAlbum(seedId ?: "", seedTitle ?: "")
                "playlist" -> WaveSeed.ByPlaylist(seedId ?: "", seedTitle ?: "")
                else -> WaveSeed.MyWave
            },
        )
        "album" -> QueueSource.Album(id ?: "")
        "playlist" -> QueueSource.Playlist(id ?: "")
        "liked" -> QueueSource.Liked
        "downloads" -> QueueSource.Downloads
        "search" -> QueueSource.Search
        "other" -> QueueSource.Other
        else -> null
    }

    companion object {
        fun of(s: QueueSource): SourceDto = when (s) {
            is QueueSource.Wave -> when (val seed = s.seed) {
                WaveSeed.MyWave -> SourceDto("wave", seedKind = "my")
                is WaveSeed.ByTrack -> SourceDto("wave", seedKind = "track", seedTrack = TrackDto.of(seed.track))
                is WaveSeed.ByArtist -> SourceDto("wave", seedKind = "artist", seedId = seed.artistId, seedTitle = seed.name)
                is WaveSeed.ByAlbum -> SourceDto("wave", seedKind = "album", seedId = seed.albumId, seedTitle = seed.title)
                is WaveSeed.ByPlaylist -> SourceDto("wave", seedKind = "playlist", seedId = seed.playlistId, seedTitle = seed.title)
            }
            is QueueSource.Album -> SourceDto("album", s.id)
            is QueueSource.Playlist -> SourceDto("playlist", s.id)
            QueueSource.Liked -> SourceDto("liked")
            QueueSource.Downloads -> SourceDto("downloads")
            QueueSource.Search -> SourceDto("search")
            QueueSource.Other -> SourceDto("other")
        }
    }
}

@Serializable
data class WaveSettingsDto(
    val activity: String? = null,
    val character: String = WaveCharacter.DEFAULT.name,
    val mood: String? = null,
    val language: String? = null,
) {
    fun toSettings() = WaveSettings(
        activity = activity?.let { runCatching { WaveActivity.valueOf(it) }.getOrNull() },
        character = runCatching { WaveCharacter.valueOf(character) }.getOrDefault(WaveCharacter.DEFAULT),
        mood = mood?.let { runCatching { WaveMood.valueOf(it) }.getOrNull() },
        language = language?.let { runCatching { WaveLanguage.valueOf(it) }.getOrNull() },
    )

    companion object {
        fun of(s: WaveSettings) = WaveSettingsDto(s.activity?.name, s.character.name, s.mood?.name, s.language?.name)
    }
}

/** Файл `queue.json` в filesDir. Запись атомарная (tmp + rename). */
class QueueSnapshotStore(private val file: File, private val json: Json) {
    fun load(): QueueSnapshot? = runCatching {
        if (!file.exists()) null else json.decodeFromString(QueueSnapshot.serializer(), file.readText())
    }.getOrNull()?.takeIf { it.tracks.isNotEmpty() }

    @Synchronized
    fun save(snapshot: QueueSnapshot) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(json.encodeToString(QueueSnapshot.serializer(), snapshot))
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
    }

    private val orderMutex = kotlinx.coroutines.sync.Mutex()
    private var lastVersion = 0L

    /** Последовательная запись: устаревшая версия (меньше уже записанной) отбрасывается. */
    suspend fun saveOrdered(version: Long, snapshot: QueueSnapshot) {
        orderMutex.withLock {
            if (version <= lastVersion) return
            lastVersion = version
            save(snapshot)
        }
    }

    @Synchronized
    fun clear() { runCatching { file.delete() } }
}
