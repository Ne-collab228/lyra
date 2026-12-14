package com.volna.music.domain.model

/*
 * Общие модели предметной области. Их используют все модули.
 * Менять только через координатора (см. docs/ARCHITECTURE.md).
 */

data class ArtistRef(val id: String?, val name: String)

data class AlbumRef(val id: String, val title: String)

enum class LikeStatus { LIKE, DISLIKE, NONE }

/** Трек YouTube Music или обычное видео YouTube, которое играем как аудио. */
data class Track(
    val videoId: String,
    val title: String,
    val artists: List<ArtistRef> = emptyList(),
    val album: AlbumRef? = null,
    val durationMs: Long? = null,
    /** Обложка максимального доступного размера. */
    val thumbnailUrl: String? = null,
    val isExplicit: Boolean = false,
    /** true — обычное видео YouTube (не музыкальный трек). */
    val isVideo: Boolean = false,
    /** setVideoId из плейлиста — нужен для удаления трека из плейлиста. */
    val setVideoId: String? = null,
    val likeStatus: LikeStatus = LikeStatus.NONE,
) {
    val artistsText: String get() = artists.joinToString(", ") { it.name }
    /** Для показа: «А, Б и В». */
    val artistsDisplay: String get() = artists.displayNames()
}

data class ArtistSummary(val id: String, val name: String, val thumbnailUrl: String? = null, val subtitle: String? = null)

data class AlbumSummary(
    val id: String,
    val title: String,
    val artists: List<ArtistRef> = emptyList(),
    val year: String? = null,
    val thumbnailUrl: String? = null,
    /** "Альбом", "Сингл", "EP" — как пришло от YouTube Music. */
    val type: String? = null,
)

data class PlaylistSummary(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val thumbnailUrl: String? = null,
)

/** Элемент полки/выдачи. */
sealed interface BrowseItem {
    data class TrackItem(val track: Track) : BrowseItem
    data class AlbumItem(val album: AlbumSummary) : BrowseItem
    data class ArtistItem(val artist: ArtistSummary) : BrowseItem
    data class PlaylistItem(val playlist: PlaylistSummary) : BrowseItem
}

/** Ссылка на страницу InnerTube (browseId + params). */
data class BrowseEndpoint(val browseId: String, val params: String? = null)

/** Полка: «Слушать снова», «Новинки», «Похожие исполнители» и т.п. */
data class Section(
    val title: String,
    val subtitle: String? = null,
    val items: List<BrowseItem>,
    val more: BrowseEndpoint? = null,
)

data class Page<T>(val items: List<T>, val continuation: String? = null)

data class Artist(
    val id: String,
    val name: String,
    val thumbnailUrl: String? = null,
    val description: String? = null,
    val subscribersText: String? = null,
    val sections: List<Section> = emptyList(),
    /** Радио артиста (если есть) — для волны по артисту. */
    val radioPlaylistId: String? = null,
    val shufflePlaylistId: String? = null,
    val isSubscribed: Boolean = false,
)

data class Album(
    val id: String,
    val playlistId: String?,
    val title: String,
    val artists: List<ArtistRef>,
    val year: String? = null,
    val thumbnailUrl: String? = null,
    val type: String? = null,
    val tracks: List<Track>,
    val isLiked: Boolean = false,
)

data class Playlist(
    val id: String,
    val title: String,
    val author: String? = null,
    val thumbnailUrl: String? = null,
    val trackCountText: String? = null,
    val tracks: List<Track>,
    val continuation: String? = null,
    val isEditable: Boolean = false,
)

enum class SearchFilter { ALL, SONGS, VIDEOS, ALBUMS, ARTISTS, PLAYLISTS }

data class SearchResults(
    val sections: List<Section>,
    val continuation: String? = null,
)

/** Плитка «Настроения и жанры». */
data class MoodCategory(val title: String, val endpoint: BrowseEndpoint, val color: Long? = null, val group: String? = null)

data class LyricLine(val startMs: Long, val text: String)

data class Lyrics(val text: String, val source: String? = null, val synced: List<LyricLine>? = null)

/** Уровни качества звука. Маппинг на itag — в docs/research/youtube.md. */
enum class AudioQuality { LOW, NORMAL, HIGH, MAX }

data class Account(
    val name: String,
    val email: String? = null,
    val handle: String? = null,
    val avatarUrl: String? = null,
    /** X-Goog-PageId для бренд-аккаунта; null — основной аккаунт. */
    val pageId: String? = null,
)

/** «А», «А и Б», «А, Б и В». */
fun List<ArtistRef>.displayNames(): String = when (size) {
    0 -> ""
    1 -> first().name
    else -> dropLast(1).joinToString(", ") { it.name } + " и " + last().name
}
