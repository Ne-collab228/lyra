package com.volna.music.data.stats

import com.volna.music.ui.di.DemoData
import java.time.LocalDate
import java.time.ZoneId
import kotlin.random.Random

/** Фейковые прослушивания для тестов агрегатов и скриншотов (детерминированно, зона UTC, «сегодня» 14.12.2026). */
object StatsFixtures {
    val zone: ZoneId = ZoneId.of("UTC")
    val today: LocalDate = LocalDate.of(2026, 12, 14)

    fun at(date: LocalDate, hour: Int = 12, minute: Int = 0): Long =
        date.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    private var seq = 0

    fun listen(
        videoId: String,
        startedAt: Long,
        playedMs: Long,
        artists: List<StatsArtist> = listOf(StatsArtist("ar_$videoId", "Artist $videoId")),
        title: String = "Track $videoId",
        durationMs: Long = 200_000,
        source: StatsSource = StatsSource.OTHER,
        offline: Boolean = false,
        tags: List<String> = emptyList(),
        thumbnailUrl: String? = null,
        outcome: ListenOutcome = ListenOutcome.COMPLETED,
    ) = ListenRecord(
        id = "l${seq++}", videoId = videoId, title = title, artists = artists, albumId = null, albumTitle = null,
        durationMs = durationMs, thumbnailUrl = thumbnailUrl, startedAt = startedAt, playedMs = playedMs, source = source,
        offline = offline, outcome = outcome, counted = ListenThreshold.counted(playedMs, durationMs), tags = tags,
    )

    private val tagSets = listOf(
        listOf("genre:indie_pop", "mood:calm"), listOf("genre:electronic", "mood:energetic"), listOf("genre:rock", "mood:happy"),
        listOf("genre:indie_pop", "mood:sad"), listOf("genre:hip_hop", "mood:energetic"), listOf("genre:lo-fi", "mood:calm"),
    )

    /** Ноябрь и первая половина декабря: ~5–9 прослушиваний в день, больше половины из волны. */
    fun demoListens(): List<ListenRecord> {
        val rnd = Random(7)
        val out = ArrayList<ListenRecord>()
        var day = LocalDate.of(2026, 10, 12)
        while (!day.isAfter(today)) {
            val n = 3 + rnd.nextInt(7) + if (day.dayOfWeek.value >= 6) 3 else 0
            repeat(n) { k ->
                // «любимые» треки встречаются чаще
                val idx = if (rnd.nextInt(100) < 45) rnd.nextInt(4) else rnd.nextInt(DemoData.tracks.size)
                val t = DemoData.tracks[idx]
                val dur = t.durationMs ?: 200_000
                val skipped = rnd.nextInt(100) < 18
                val played = if (skipped) 4_000L + rnd.nextInt(20_000) else dur - rnd.nextInt(5_000)
                out += listen(
                    videoId = t.videoId, startedAt = at(day, 8 + k * 2 % 14, rnd.nextInt(50)), playedMs = played,
                    artists = t.artists.map { StatsArtist(it.id, it.name) }, title = t.title, durationMs = dur,
                    source = if (rnd.nextInt(100) < 58) StatsSource.WAVE else listOf(StatsSource.PLAYLIST, StatsSource.ALBUM, StatsSource.DOWNLOADS, StatsSource.LIKED).random(rnd),
                    offline = rnd.nextInt(100) < 12, tags = tagSets[idx % tagSets.size],
                    outcome = if (skipped) ListenOutcome.SKIPPED else ListenOutcome.COMPLETED,
                )
            }
            day = day.plusDays(1)
        }
        return out
    }

    fun demoWaveEvents(): List<WaveEventRecord> = buildList {
        val ids = DemoData.tracks.map { it.videoId }
        for (i in 0 until 23) add(WaveEventRecord(at(LocalDate.of(2026, 12, 1 + i % 13), 15), WaveEventType.LIKE, ids[i % ids.size], null))
        for (i in 0 until 9) add(WaveEventRecord(at(LocalDate.of(2026, 12, 2 + i), 17), WaveEventType.ADD_TO_PLAYLIST, ids[(i * 2) % ids.size], null))
        for (i in 0 until 5) add(WaveEventRecord(at(LocalDate.of(2026, 12, 3 + i), 19), WaveEventType.DOWNLOAD, ids[(i * 3) % ids.size], null))
        for (i in 0 until 7) add(WaveEventRecord(at(LocalDate.of(2026, 12, 1 + i), 11), WaveEventType.NEW_ARTIST, ids[i], "ar$i"))
    }
}
