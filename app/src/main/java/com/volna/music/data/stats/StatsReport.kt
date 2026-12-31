package com.volna.music.data.stats

import androidx.compose.runtime.Immutable

@Immutable
data class BucketStat(val label: String, val startMs: Long, val playedMs: Long, val plays: Int, val title: String = label)

@Immutable
data class ArtistStat(val key: String, val id: String?, val name: String, val playedMs: Long, val plays: Int, val coverUrl: String?, val topTrackTitle: String?)

@Immutable
data class TrackStat(
    val videoId: String, val title: String, val artistsText: String, val coverUrl: String?,
    val playedMs: Long, val plays: Int,
)

@Immutable
data class TagStat(val tag: String, val label: String, val playedMs: Long, val plays: Int)

/** Блок «Моя волна». */
@Immutable
data class WaveStats(
    val playedMs: Long = 0,
    /** Сколько треков из волны засчитано прослушанными. */
    val plays: Int = 0,
    val liked: Int = 0,
    val addedToPlaylists: Int = 0,
    val downloaded: Int = 0,
    val newArtists: Int = 0,
) {
    val isEmpty: Boolean get() = playedMs == 0L && plays == 0 && liked == 0 && addedToPlaylists == 0 && downloaded == 0 && newArtists == 0
}

@Immutable
data class StatsReport(
    val period: StatsPeriod,
    /** Всё реально проигранное время (включая недослушанные треки). */
    val totalPlayedMs: Long = 0,
    /** Прослушано (порог ≥30 с / ≥50%). */
    val plays: Int = 0,
    val skips: Int = 0,
    val distinctTracks: Int = 0,
    val distinctArtists: Int = 0,
    val activeDays: Int = 0,
    val offlinePlayedMs: Long = 0,
    val buckets: List<BucketStat> = emptyList(),
    val topArtists: List<ArtistStat> = emptyList(),
    val topTracks: List<TrackStat> = emptyList(),
    val topGenres: List<TagStat> = emptyList(),
    val topMoods: List<TagStat> = emptyList(),
    /** Есть согласие на жанры; [topGenres] считаются по [genreCoveredMs], [genrePendingMs] — ещё не спрашивали. */
    val genresEnabled: Boolean = false,
    val genreCoveredMs: Long = 0,
    val genrePendingMs: Long = 0,
    val wave: WaveStats = WaveStats(),
) {
    val isEmpty: Boolean get() = totalPlayedMs <= 0L && plays == 0
    val artistOfPeriod: ArtistStat? get() = topArtists.firstOrNull()
    val trackOfPeriod: TrackStat? get() = topTracks.firstOrNull()
    val maxBucketMs: Long get() = buckets.maxOfOrNull { it.playedMs } ?: 0L

    companion object {
        fun empty(period: StatsPeriod) = StatsReport(period)
    }
}
