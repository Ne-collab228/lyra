package com.volna.music.data.stats

import com.volna.music.domain.QueueSource
import kotlinx.serialization.Serializable

/** Откуда играл трек (для статистики). */
enum class StatsSource {
    WAVE, PLAYLIST, ALBUM, SEARCH, DOWNLOADS, LIKED, OTHER;

    companion object {
        fun of(source: QueueSource?): StatsSource = when (source) {
            is QueueSource.Wave -> WAVE
            is QueueSource.Album -> ALBUM
            is QueueSource.Playlist -> PLAYLIST
            QueueSource.Liked -> LIKED
            QueueSource.Downloads -> DOWNLOADS
            QueueSource.Search -> SEARCH
            QueueSource.Other, null -> OTHER
        }
        fun parse(name: String): StatsSource = entries.firstOrNull { it.name == name } ?: OTHER
    }
}

/** INTERRUPTED — прослушивание оборвано системой (остановка сервиса, чекпоинт без финала): не пропуск и не дослушивание. */
enum class ListenOutcome { COMPLETED, SKIPPED, INTERRUPTED }

/** Исполнитель трека (с id, если он известен). */
@Serializable
data class StatsArtist(val id: String? = null, val name: String) {
    /** Ключ группировки: id канала или нормализованное имя (если у артиста нет id). */
    val key: String get() = id?.takeIf { it.isNotBlank() } ?: ("n:" + name.trim().lowercase())
}

/** События «из волны», которые не сводятся к прослушиванию. */
enum class WaveEventType { LIKE, ADD_TO_PLAYLIST, DOWNLOAD, NEW_ARTIST }

/** Одно прослушивание (после разбора из БД). */
data class ListenRecord(
    val id: String,
    val videoId: String,
    val title: String,
    val artists: List<StatsArtist>,
    val albumId: String?,
    val albumTitle: String?,
    val durationMs: Long,
    val thumbnailUrl: String?,
    val startedAt: Long,
    /** Реально проигранные мс (пауза, перемотка и буферизация не входят). */
    val playedMs: Long,
    val source: StatsSource,
    /** Играло из скачанного файла или без сети. */
    val offline: Boolean,
    val outcome: ListenOutcome,
    /** Достигнут порог «прослушан» (≥30 с или ≥50% длины). */
    val counted: Boolean,
    /** Теги из волны: `genre:…`, `mood:…`. */
    val tags: List<String>,
) {
    val artistsText: String get() = artists.joinToString(", ") { it.name }
}

data class WaveEventRecord(
    val at: Long,
    val type: WaveEventType,
    val videoId: String,
    val artistKey: String?,
)

/** Порог «прослушан»: 30 секунд или половина трека, смотря что наступит раньше. */
object ListenThreshold {
    const val MIN_PLAYED_MS = 30_000L
    const val MIN_FRACTION = 0.5
    /** Меньше этого не пишем вовсе (случайное касание). */
    const val DISCARD_BELOW_MS = 1_000L

    fun counted(playedMs: Long, durationMs: Long): Boolean =
        playedMs >= MIN_PLAYED_MS || (durationMs > 0 && playedMs >= durationMs * MIN_FRACTION)
}
