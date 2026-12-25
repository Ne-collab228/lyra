package com.volna.music.desktop.data

import com.volna.music.domain.model.AlbumRef
import com.volna.music.domain.model.AlbumSummary
import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.ArtistSummary
import com.volna.music.domain.model.BrowseEndpoint
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.LikeStatus
import com.volna.music.domain.model.PlaylistSummary
import com.volna.music.domain.model.Section
import com.volna.music.domain.model.Track
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Последние главная, список плейлистов и первая страница «Мне нравится» на диске: их показывают сразу при запуске.
 * Один файл и один владелец: чужое не читается и стирается. Только разобранные поля моделей — ни ответов сервера,
 * ни cookie, ни токенов продолжения. Испорченный или слишком большой файл удаляется, запуск идёт без кэша.
 */
class LibraryCache(private val dir: File, private val log: (String) -> Unit, private val maxBytes: Int = MAX_BYTES) {
    private val file = File(dir, "library.json")
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val lock = Any()
    private var loaded: CacheData? = null

    /** Растёт при [clear]: ответ, запрошенный до очистки, в кэш не попадает. */
    @Volatile var epoch = 0
        private set

    fun home(owner: String): List<Section>? = read(owner)?.home?.map { it.toModel() }
    fun playlists(owner: String): List<PlaylistSummary>? = read(owner)?.playlists?.map { it.toModel() }
    fun liked(owner: String): List<Track>? = read(owner)?.liked?.map { it.toModel() }

    fun saveHome(owner: String, sections: List<Section>, startedEpoch: Int) = update(owner, startedEpoch) { data ->
        data.copy(home = sections.take(MAX_SECTIONS).map { SectionDto.of(it) })
    }

    fun savePlaylists(owner: String, list: List<PlaylistSummary>, startedEpoch: Int) = update(owner, startedEpoch) { data ->
        data.copy(playlists = list.take(MAX_PLAYLISTS).map { PlaylistDto.of(it) })
    }

    fun saveLiked(owner: String, tracks: List<Track>, startedEpoch: Int) = update(owner, startedEpoch) { data ->
        data.copy(liked = tracks.take(MAX_LIKED).map { TrackDto.of(it) })
    }

    /** Оценку сняли: при следующем запуске трека в «Мне нравится» быть не должно. */
    fun removeLiked(owner: String, videoId: String) = update(owner, epoch) { data ->
        data.copy(liked = data.liked?.filterNot { it.id == videoId })
    }

    fun clear() = synchronized(lock) {
        epoch++
        loaded = null
        // вместе с остатками временных файлов
        dir.listFiles()?.forEach { runCatching { it.delete() } }
        if (file.exists()) log("кэш коллекции: удалить файл не удалось")
        Unit
    }

    private fun read(owner: String): CacheData? = synchronized(lock) {
        val data = loaded ?: load() ?: return null
        if (data.owner != owner) {
            clear()
            return null
        }
        loaded = data
        data
    }

    private fun load(): CacheData? {
        if (!file.isFile) return null
        return try {
            require(file.length() <= maxBytes) { "слишком большой" }
            val data = json.decodeFromString(CacheData.serializer(), String(com.volna.music.util.readFileShared(file), Charsets.UTF_8))
            require(data.version == VERSION) { "другая версия" }
            data
        } catch (e: Exception) {
            // не откладываем в сторону, как прочие данные: копия пережила бы выход из аккаунта
            log("кэш коллекции не читается (${e.javaClass.simpleName}), удаляю")
            runCatching { file.delete() }
            null
        }
    }

    private fun update(owner: String, startedEpoch: Int, change: (CacheData) -> CacheData) {
        synchronized(lock) {
            if (startedEpoch != epoch) return
            val old = (loaded ?: load())?.takeIf { it.owner == owner } ?: CacheData(VERSION, owner)
            val new = change(old)
            if (new == old && file.isFile) return
            loaded = new
            var bytes = encode(new)
            // не влезает — главную и лайки режем вдвое, пока не влезет
            var cut = new
            while (bytes.size > maxBytes) {
                val smaller = cut.copy(
                    home = cut.home?.let { it.take(it.size / 2) },
                    liked = cut.liked?.let { it.take(it.size / 2) },
                    playlists = cut.playlists?.let { it.take(it.size / 2) },
                )
                if (smaller == cut) return
                cut = smaller
                bytes = encode(cut)
            }
            try {
                SafeFiles.writeAtomic(file, bytes)
            } catch (e: Exception) {
                log("кэш коллекции не записан: ${e.javaClass.simpleName}")
            }
        }
    }

    private fun encode(data: CacheData) = json.encodeToString(CacheData.serializer(), data).toByteArray(Charsets.UTF_8)

    private companion object {
        const val VERSION = 1
        const val MAX_BYTES = 2 * 1024 * 1024
        const val MAX_SECTIONS = 20
        const val MAX_PLAYLISTS = 500
        const val MAX_LIKED = 200
    }
}

@Serializable
private data class CacheData(
    val version: Int,
    val owner: String,
    val home: List<SectionDto>? = null,
    val playlists: List<PlaylistDto>? = null,
    val liked: List<TrackDto>? = null,
)

@Serializable
private data class ArtistRefDto(val id: String? = null, val name: String) {
    fun toModel() = ArtistRef(id, name)
}

private fun List<ArtistRef>.toDto() = map { ArtistRefDto(it.id, it.name) }

@Serializable
private data class TrackDto(
    val id: String,
    val title: String,
    val artists: List<ArtistRefDto> = emptyList(),
    val albumId: String? = null,
    val album: String? = null,
    val durationMs: Long? = null,
    val cover: String? = null,
    val explicit: Boolean = false,
    val video: Boolean = false,
    val like: String = "NONE",
) {
    fun toModel() = Track(
        videoId = id, title = title, artists = artists.map { it.toModel() },
        album = if (albumId != null && album != null) AlbumRef(albumId, album) else null,
        durationMs = durationMs, thumbnailUrl = cover, isExplicit = explicit, isVideo = video,
        likeStatus = LikeStatus.entries.firstOrNull { it.name == like } ?: LikeStatus.NONE,
    )

    companion object {
        fun of(t: Track) = TrackDto(
            t.videoId, t.title, t.artists.toDto(), t.album?.id, t.album?.title, t.durationMs, t.thumbnailUrl,
            t.isExplicit, t.isVideo, t.likeStatus.name,
        )
    }
}

@Serializable
private data class AlbumDto(
    val id: String,
    val title: String,
    val artists: List<ArtistRefDto> = emptyList(),
    val year: String? = null,
    val cover: String? = null,
    val type: String? = null,
) {
    fun toModel() = AlbumSummary(id, title, artists.map { it.toModel() }, year, cover, type)

    companion object {
        fun of(a: AlbumSummary) = AlbumDto(a.id, a.title, a.artists.toDto(), a.year, a.thumbnailUrl, a.type)
    }
}

@Serializable
private data class ArtistDto(val id: String, val name: String, val cover: String? = null, val subtitle: String? = null) {
    fun toModel() = ArtistSummary(id, name, cover, subtitle)
}

@Serializable
private data class PlaylistDto(val id: String, val title: String, val subtitle: String? = null, val cover: String? = null) {
    fun toModel() = PlaylistSummary(id, title, subtitle, cover)

    companion object {
        fun of(p: PlaylistSummary) = PlaylistDto(p.id, p.title, p.subtitle, p.thumbnailUrl)
    }
}

/** Элемент полки: заполнено ровно одно поле. */
@Serializable
private data class ItemDto(
    val track: TrackDto? = null,
    val album: AlbumDto? = null,
    val artist: ArtistDto? = null,
    val playlist: PlaylistDto? = null,
) {
    fun toModel(): BrowseItem? = track?.let { BrowseItem.TrackItem(it.toModel()) }
        ?: album?.let { BrowseItem.AlbumItem(it.toModel()) }
        ?: artist?.let { BrowseItem.ArtistItem(it.toModel()) }
        ?: playlist?.let { BrowseItem.PlaylistItem(it.toModel()) }

    companion object {
        fun of(item: BrowseItem) = when (item) {
            is BrowseItem.TrackItem -> ItemDto(track = TrackDto.of(item.track))
            is BrowseItem.AlbumItem -> ItemDto(album = AlbumDto.of(item.album))
            is BrowseItem.ArtistItem -> ItemDto(artist = item.artist.let { ArtistDto(it.id, it.name, it.thumbnailUrl, it.subtitle) })
            is BrowseItem.PlaylistItem -> ItemDto(playlist = PlaylistDto.of(item.playlist))
        }
    }
}

@Serializable
private data class SectionDto(
    val title: String,
    val subtitle: String? = null,
    val items: List<ItemDto> = emptyList(),
    val moreId: String? = null,
    val moreParams: String? = null,
) {
    fun toModel() = Section(title, subtitle, items.mapNotNull { it.toModel() }, moreId?.let { BrowseEndpoint(it, moreParams) })

    companion object {
        private const val MAX_ITEMS = 40

        fun of(s: Section) = SectionDto(s.title, s.subtitle, s.items.take(MAX_ITEMS).map { ItemDto.of(it) }, s.more?.browseId, s.more?.params)
    }
}
