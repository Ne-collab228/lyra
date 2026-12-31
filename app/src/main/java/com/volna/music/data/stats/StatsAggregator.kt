package com.volna.music.data.stats

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Чистая функция: прослушивания + события волны → отчёт за период. Без Android и БД, считается на фейковых данных.
 *
 * Правила:
 *  - время — сумма реально проигранного ([ListenRecord.playedMs]) по ВСЕМ записям периода;
 *  - «прослушано» (plays) — только записи с [ListenRecord.counted] (≥30 с или ≥50% длины);
 *  - исполнители: трек с несколькими артистами засчитывается каждому (полное время и прослушивание);
 *  - топ исполнителей — по времени, топ треков — по числу прослушиваний, затем по времени;
 *  - обложка исполнителя — обложка его самого прослушиваемого трека периода;
 *  - жанр — по артистам прослушивания ([genres]) на момент отчёта, время трека идёт одному жанру: первого артиста,
 *    чей жанр известен. Угаданные теги волны в жанры не идут (настроения берутся из них).
 */
object StatsAggregator {

    fun aggregate(
        period: StatsPeriod,
        listens: List<ListenRecord>,
        events: List<WaveEventRecord>,
        zone: ZoneId = ZoneId.systemDefault(),
        today: LocalDate = LocalDate.now(zone),
        topN: Int = 10,
        /** Ключ [ArtistNames.key] → жанр Apple (null — не нашлось); null целиком — жанры выключены. */
        genres: Map<String, String?>? = null,
    ): StatsReport {
        val from = period.fromMs(zone)
        val to = period.toMs(zone)
        val inPeriod = listens.filter { it.startedAt in from until to }
        val waveEvents = events.filter { it.at in from until to }
        val buckets = bucketsFor(period, zone, inPeriod.minOfOrNull { it.startedAt } ?: listens.minOfOrNull { it.startedAt }, today)
        if (inPeriod.isEmpty() && waveEvents.isEmpty()) return StatsReport(period, genresEnabled = genres != null, buckets = buckets.map { BucketStat(it.label, it.startMs, 0, 0, it.title) })

        val counted = inPeriod.filter { it.counted }

        // график
        val bucketMs = LongArray(buckets.size)
        val bucketPlays = IntArray(buckets.size)
        for (l in inPeriod) {
            val i = bucketIndex(buckets, l.startedAt)
            if (i >= 0) { bucketMs[i] += l.playedMs; if (l.counted) bucketPlays[i]++ }
        }

        // исполнители
        class ArtistAcc(val key: String, var id: String?, var name: String) {
            var ms = 0L; var plays = 0
            val byTrack = HashMap<String, TrackAcc>()
        }
        val artists = HashMap<String, ArtistAcc>()
        class TagAcc(val tag: String) { var ms = 0L; var plays = 0 }
        val tagAcc = HashMap<String, TagAcc>()
        val trackAcc = HashMap<String, TrackAcc>()
        val days = HashSet<LocalDate>()
        val genreAcc = HashMap<String, TagAcc>()
        var genreCoveredMs = 0L
        var genrePendingMs = 0L

        for (l in inPeriod) {
            days += Instant.ofEpochMilli(l.startedAt).atZone(zone).toLocalDate()
            val t = trackAcc.getOrPut(l.videoId) { TrackAcc(l.videoId) }
            t.add(l)
            for (a in l.artists.distinctBy { it.key }) {
                val acc = artists.getOrPut(a.key) { ArtistAcc(a.key, a.id, a.name) }
                acc.ms += l.playedMs
                if (l.counted) acc.plays++
                acc.byTrack.getOrPut(l.videoId) { TrackAcc(l.videoId) }.add(l)
            }
            if (genres != null && l.durationMs <= GENRE_MAX_TRACK_MS) {
                val keys = l.artists.map { ArtistNames.key(it.name) }.filter { it.isNotEmpty() }
                val label = keys.firstNotNullOfOrNull { genres[it] }?.let(GenreNames::label)
                if (label != null) {
                    genreCoveredMs += l.playedMs
                    val acc = genreAcc.getOrPut(label) { TagAcc("genre:$label") }
                    acc.ms += l.playedMs
                    if (l.counted) acc.plays++
                } else if (keys.any { it !in genres }) {
                    genrePendingMs += l.playedMs
                }
            }
            for (tag in l.tags.distinct()) {
                val acc = tagAcc.getOrPut(tag) { TagAcc(tag) }
                acc.ms += l.playedMs
                if (l.counted) acc.plays++
            }
        }

        val topArtists = artists.values
            .sortedWith(compareByDescending<ArtistAcc> { it.ms }.thenByDescending { it.plays }.thenBy { it.name })
            .take(topN)
            .map { a ->
                val best = a.byTrack.values.maxWithOrNull(compareBy<TrackAcc> { it.plays }.thenBy { it.ms })
                ArtistStat(a.key, a.id, a.name, a.ms, a.plays, best?.cover, best?.title)
            }
        val topTracks = trackAcc.values
            .filter { it.plays > 0 }
            .sortedWith(compareByDescending<TrackAcc> { it.plays }.thenByDescending { it.ms }.thenBy { it.title })
            .take(topN)
            .map { TrackStat(it.videoId, it.title, it.artistsText, it.cover, it.ms, it.plays) }
        fun tagStats(prefix: String) = tagAcc.values.filter { it.tag.startsWith(prefix) }
            .sortedWith(compareByDescending<TagAcc> { it.ms }.thenByDescending { it.plays }.thenBy { it.tag })
            .take(topN)
            .map { TagStat(it.tag, tagLabel(it.tag), it.ms, it.plays) }

        // волна
        val waveListens = inPeriod.filter { it.source == StatsSource.WAVE }
        fun distinct(type: WaveEventType) = waveEvents.filter { it.type == type }.map { if (type == WaveEventType.NEW_ARTIST) it.artistKey ?: it.videoId else it.videoId }.toSet().size
        val wave = WaveStats(
            playedMs = waveListens.sumOf { it.playedMs },
            plays = waveListens.count { it.counted },
            liked = distinct(WaveEventType.LIKE),
            addedToPlaylists = distinct(WaveEventType.ADD_TO_PLAYLIST),
            downloaded = distinct(WaveEventType.DOWNLOAD),
            newArtists = distinct(WaveEventType.NEW_ARTIST),
        )

        return StatsReport(
            period = period,
            totalPlayedMs = inPeriod.sumOf { it.playedMs },
            plays = counted.size,
            skips = inPeriod.count { !it.counted && it.outcome == ListenOutcome.SKIPPED },
            distinctTracks = counted.map { it.videoId }.toSet().size,
            distinctArtists = counted.flatMap { l -> l.artists.map { it.key } }.toSet().size,
            activeDays = days.size,
            offlinePlayedMs = inPeriod.filter { it.offline }.sumOf { it.playedMs },
            buckets = buckets.mapIndexed { i, b -> BucketStat(b.label, b.startMs, bucketMs[i], bucketPlays[i], b.title) },
            topArtists = topArtists,
            topTracks = topTracks,
            topGenres = genreAcc.values
                .sortedWith(compareByDescending<TagAcc> { it.ms }.thenByDescending { it.plays }.thenBy { it.tag })
                .take(topN)
                .map { TagStat(it.tag, it.tag.substringAfter(':'), it.ms, it.plays) },
            genresEnabled = genres != null,
            genreCoveredMs = genreCoveredMs,
            genrePendingMs = genrePendingMs,
            topMoods = tagStats("mood:"),
            wave = wave,
        )
    }

    private fun bucketIndex(buckets: List<BucketRange>, at: Long): Int {
        var lo = 0; var hi = buckets.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val b = buckets[mid]
            when {
                at < b.startMs -> hi = mid - 1
                at >= b.endMs -> lo = mid + 1
                else -> return mid
            }
        }
        return -1
    }

    private class TrackAcc(val videoId: String) {
        var title = ""; var artistsText = ""; var cover: String? = null
        var ms = 0L; var plays = 0
        fun add(l: ListenRecord) {
            title = l.title; artistsText = l.artistsText
            if (cover == null) cover = l.thumbnailUrl
            ms += l.playedMs
            if (l.counted) plays++
        }
    }

    private val moodLabels = mapOf("energetic" to "Энергичное", "happy" to "Весёлое", "calm" to "Спокойное", "sad" to "Грустное")

    /** `genre:hip_hop` → «Hip hop», `mood:calm` → «Спокойное». */
    fun tagLabel(tag: String): String {
        val name = tag.substringAfter(':')
        if (tag.startsWith("mood:")) return moodLabels[name] ?: name.replaceFirstChar { it.uppercase() }
        return name.replace('_', ' ').replace('-', ' ').trim().replaceFirstChar { it.uppercase() }
    }
}

internal fun ListenEntity.toRecord(): ListenRecord = ListenRecord(
    id = id, videoId = videoId, title = title, artists = decodeArtists(artistsJson), albumId = albumId, albumTitle = albumTitle,
    durationMs = durationMs, thumbnailUrl = thumbnailUrl, startedAt = startedAt, playedMs = playedMs,
    source = StatsSource.parse(source), offline = offline,
    outcome = ListenOutcome.entries.firstOrNull { it.name == outcome } ?: ListenOutcome.SKIPPED,
    counted = counted, tags = tags.split(' ').filter { it.isNotBlank() },
)

internal fun WaveEventEntity.toRecord(): WaveEventRecord = WaveEventRecord(
    at = at, type = WaveEventType.entries.firstOrNull { it.name == type } ?: WaveEventType.LIKE, videoId = videoId, artistKey = artistKey,
)
