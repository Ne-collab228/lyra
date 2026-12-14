package com.volna.music.data.stats

import com.volna.music.data.stats.StatsFixtures.at
import com.volna.music.data.stats.StatsFixtures.listen
import com.volna.music.data.stats.StatsFixtures.today
import com.volna.music.data.stats.StatsFixtures.zone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class StatsAggregatorTest {
    private val dec = StatsPeriod.current(PeriodKind.MONTH, today)
    private fun agg(period: StatsPeriod, l: List<ListenRecord>, e: List<WaveEventRecord> = emptyList()) =
        StatsAggregator.aggregate(period, l, e, zone, today)

    private val d1 = LocalDate.of(2026, 12, 1)

    @Test fun `total time counts everything played but plays count only listened tracks`() {
        val r = agg(dec, listOf(
            listen("a", at(d1), 200_000),                        // дослушан
            listen("b", at(d1), 29_000),                         // 29 с из 200 — не засчитан
            listen("c", at(d1), 30_000),                         // ровно 30 с — засчитан
            listen("d", at(d1), 20_000, durationMs = 40_000),    // половина короткого трека — засчитан
        ))
        assertEquals(279_000, r.totalPlayedMs)
        assertEquals(3, r.plays)
        assertEquals(3, r.distinctTracks)
    }

    @Test fun `listening threshold boundaries`() {
        assertFalse(ListenThreshold.counted(29_999, 200_000))
        assertTrue(ListenThreshold.counted(30_000, 200_000))
        assertTrue(ListenThreshold.counted(100_000, 200_000))
        assertFalse(ListenThreshold.counted(19_999, 40_000))
        assertTrue(ListenThreshold.counted(20_000, 40_000))
        assertFalse(ListenThreshold.counted(10_000, 0)) // длительность неизвестна: только порог 30 с
        assertTrue(ListenThreshold.counted(30_000, 0))
    }

    @Test fun `period filter month week year and all`() {
        val l = listOf(
            listen("nov", at(LocalDate.of(2026, 11, 30), 23, 59), 100_000),
            listen("dec1", at(LocalDate.of(2026, 12, 1), 0, 0), 100_000),
            listen("dec31", at(LocalDate.of(2026, 12, 31), 23, 59), 100_000),
            listen("jan", at(LocalDate.of(2027, 1, 1), 0, 0), 100_000),
            listen("y25", at(LocalDate.of(2025, 6, 1)), 100_000),
        )
        assertEquals(setOf("dec1", "dec31"), agg(dec, l).topTracks.map { it.videoId }.toSet())
        assertEquals(setOf("nov"), agg(dec.shifted(-1), l).topTracks.map { it.videoId }.toSet())
        assertEquals(3, agg(StatsPeriod.current(PeriodKind.YEAR, today), l).plays)
        assertEquals(5, agg(StatsPeriod.current(PeriodKind.ALL, today), l).plays)
        assertEquals(1, agg(StatsPeriod.current(PeriodKind.YEAR, today).shifted(-1), l).plays)
    }

    @Test fun `week is Monday to Sunday`() {
        // 14.12.2026 — понедельник
        val week = StatsPeriod.current(PeriodKind.WEEK, today)
        assertEquals(LocalDate.of(2026, 12, 14), week.startDate())
        val l = listOf(
            listen("sunBefore", at(LocalDate.of(2026, 12, 13), 23, 59), 100_000),
            listen("mon", at(LocalDate.of(2026, 12, 14), 0, 0), 100_000),
            listen("sun", at(LocalDate.of(2026, 12, 20), 23, 59), 100_000),
            listen("monNext", at(LocalDate.of(2026, 12, 21), 0, 0), 100_000),
        )
        val r = agg(week, l)
        assertEquals(setOf("mon", "sun"), r.topTracks.map { it.videoId }.toSet())
        assertEquals(7, r.buckets.size)
        assertEquals(listOf("пн", "вт", "ср", "чт", "пт", "сб", "вс"), r.buckets.map { it.label })
        assertEquals(100_000, r.buckets[0].playedMs)
        assertEquals(100_000, r.buckets[6].playedMs)
    }

    @Test fun `chart buckets by days months and years`() {
        val l = listOf(
            listen("a", at(LocalDate.of(2026, 12, 5)), 60_000), listen("b", at(LocalDate.of(2026, 12, 5), 20), 40_000),
            listen("c", at(LocalDate.of(2026, 12, 31)), 50_000),
        )
        val m = agg(dec, l)
        assertEquals(31, m.buckets.size)
        assertEquals(100_000, m.buckets[4].playedMs)
        assertEquals(2, m.buckets[4].plays)
        assertEquals(50_000, m.buckets[30].playedMs)
        assertEquals(m.totalPlayedMs, m.buckets.sumOf { it.playedMs })
        val y = agg(StatsPeriod.current(PeriodKind.YEAR, today), l)
        assertEquals(12, y.buckets.size)
        assertEquals(150_000, y.buckets[11].playedMs)
        // всё время: меньше 18 месяцев — по месяцам, больше — по годам
        val short = agg(StatsPeriod.current(PeriodKind.ALL, today), l + listen("old", at(LocalDate.of(2026, 3, 3)), 10_000))
        assertEquals(10, short.buckets.size)
        val long = agg(StatsPeriod.current(PeriodKind.ALL, today), l + listen("old", at(LocalDate.of(2022, 3, 3)), 10_000))
        assertEquals(listOf("2022", "2023", "2024", "2025", "2026"), long.buckets.map { it.label })
        assertEquals(10_000, long.buckets[0].playedMs)
    }

    @Test fun `top artists by time top tracks by plays with ties by time`() {
        val x = StatsArtist("X", "Икс"); val y = StatsArtist("Y", "Игрек")
        val l = buildList {
            repeat(3) { add(listen("t1", at(d1, 10 + it), 180_000, listOf(x), "Раз")) }          // Икс: 540 с, 3 раза
            repeat(2) { add(listen("t2", at(d1, 14 + it), 200_000, listOf(y), "Два")) }          // Игрек: 400 с
            add(listen("t3", at(d1, 18), 260_000, listOf(y), "Три", durationMs = 260_000))       // Игрек +260 = 660 с
            add(listen("t2", at(d1, 19), 10_000, listOf(y), "Два"))                              // недослушан: время идёт, прослушивание нет
        }
        val r = agg(dec, l)
        assertEquals(listOf("Игрек", "Икс"), r.topArtists.map { it.name })
        assertEquals(670_000, r.topArtists[0].playedMs)
        assertEquals(3, r.topArtists[0].plays)
        assertEquals("Игрек", r.artistOfPeriod?.name)
        assertEquals(listOf("t1", "t2", "t3"), r.topTracks.map { it.videoId })      // 3, 2, 1 прослушивание
        assertEquals(2, r.topTracks[1].plays)
        assertEquals(410_000, r.topTracks[1].playedMs)
        assertEquals("Раз", r.trackOfPeriod?.title)
    }

    @Test fun `tracks of several artists credit each artist and artists without id group by name`() {
        val l = listOf(
            listen("f", at(d1), 100_000, listOf(StatsArtist("A", "Аа"), StatsArtist(null, "Бб"))),
            listen("g", at(d1, 13), 50_000, listOf(StatsArtist(null, " бб "))),
        )
        val r = agg(dec, l)
        assertEquals(2, r.distinctArtists)
        val bb = r.topArtists.first { it.name.trim().equals("бб", true) || it.name == "Бб" }
        assertEquals(150_000, bb.playedMs)
        assertEquals(2, bb.plays)
        assertEquals(100_000, r.topArtists.first { it.id == "A" }.playedMs)
    }

    @Test fun `top lists are limited to ten`() {
        val l = (0 until 25).map { listen("v$it", at(d1), 100_000L + it) }
        val r = agg(dec, l)
        assertEquals(10, r.topTracks.size)
        assertEquals(10, r.topArtists.size)
    }

    @Test fun `genres and moods with labels`() {
        val l = listOf(
            listen("a", at(d1), 100_000, tags = listOf("genre:hip_hop", "mood:energetic")),
            listen("b", at(d1, 13), 200_000, tags = listOf("genre:indie_pop", "mood:calm")),
            listen("c", at(d1, 14), 50_000, tags = listOf("genre:indie_pop")),
        )
        val r = agg(dec, l)
        assertEquals(listOf("Indie pop", "Hip hop"), r.topGenres.map { it.label })
        assertEquals(250_000, r.topGenres[0].playedMs)
        assertEquals(listOf("Спокойное", "Энергичное"), r.topMoods.map { it.label })
    }

    @Test fun `offline listening is counted separately and still counted in totals`() {
        val l = listOf(listen("a", at(d1), 100_000, offline = true), listen("b", at(d1), 50_000))
        val r = agg(dec, l)
        assertEquals(150_000, r.totalPlayedMs)
        assertEquals(100_000, r.offlinePlayedMs)
        assertEquals(2, r.plays)
    }

    @Test fun `wave block time plays likes playlists downloads and new artists`() {
        val l = listOf(
            listen("w1", at(d1), 200_000, source = StatsSource.WAVE),
            listen("w2", at(d1, 13), 20_000, source = StatsSource.WAVE),        // не засчитан, но звучал
            listen("p1", at(d1, 14), 300_000, source = StatsSource.PLAYLIST),
        )
        val e = listOf(
            WaveEventRecord(at(d1), WaveEventType.LIKE, "w1", null),
            WaveEventRecord(at(d1, 13), WaveEventType.LIKE, "w1", null),         // повторный лайк того же трека — один
            WaveEventRecord(at(d1, 14), WaveEventType.LIKE, "w3", null),
            WaveEventRecord(at(d1), WaveEventType.ADD_TO_PLAYLIST, "w1", null),
            WaveEventRecord(at(d1), WaveEventType.DOWNLOAD, "w1", null),
            WaveEventRecord(at(d1), WaveEventType.NEW_ARTIST, "w1", "A"),
            WaveEventRecord(at(d1), WaveEventType.NEW_ARTIST, "w3", "B"),
            WaveEventRecord(at(LocalDate.of(2026, 11, 1)), WaveEventType.LIKE, "old", null), // другой период
        )
        val w = agg(dec, l, e).wave
        assertEquals(220_000, w.playedMs)
        assertEquals(1, w.plays)
        assertEquals(2, w.liked)
        assertEquals(1, w.addedToPlaylists)
        assertEquals(1, w.downloaded)
        assertEquals(2, w.newArtists)
        assertFalse(w.isEmpty)
        assertTrue(agg(dec, listOf(listen("p", at(d1), 100_000))).wave.isEmpty)
    }

    @Test fun `empty period gives empty report with zero buckets and no tops`() {
        val r = agg(dec, emptyList())
        assertTrue(r.isEmpty)
        assertEquals(31, r.buckets.size)
        assertNull(r.artistOfPeriod); assertNull(r.trackOfPeriod)
        assertTrue(agg(StatsPeriod.current(PeriodKind.ALL, today), emptyList()).isEmpty)
    }

    @Test fun `artist cover is the cover of the most played track`() {
        val a = StatsArtist("A", "Аа")
        val l = listOf(
            listen("x", at(d1), 100_000, listOf(a), thumbnailUrl = "http://x"),
            listen("y", at(d1, 13), 100_000, listOf(a), thumbnailUrl = "http://y"),
            listen("y", at(d1, 14), 100_000, listOf(a), thumbnailUrl = "http://y"),
        )
        assertEquals("http://y", agg(dec, l).topArtists[0].coverUrl)
    }

    @Test fun `period navigation helpers and titles`() {
        assertEquals("Декабрь 2026", dec.title(today))
        assertEquals("Ноябрь 2026", dec.shifted(-1).title(today))
        assertEquals("Январь 2027", dec.shifted(1).title(today))
        assertEquals("Эта неделя", StatsPeriod.current(PeriodKind.WEEK, today).title(today))
        assertEquals("7–13 дек.", StatsPeriod.current(PeriodKind.WEEK, today).shifted(-1).title(today))
        assertTrue(dec.isCurrent(today)); assertFalse(dec.shifted(-1).isCurrent(today))
        assertEquals("Всё время", StatsPeriod.current(PeriodKind.ALL, today).title(today))
    }

    @Test fun `demo data aggregates sensibly`() {
        val r = agg(dec, StatsFixtures.demoListens(), StatsFixtures.demoWaveEvents())
        assertTrue(r.plays > 30)
        assertEquals(r.totalPlayedMs, r.buckets.sumOf { it.playedMs })
        assertTrue(r.topArtists.size == 10)
        assertTrue(r.wave.plays > 0 && r.wave.liked > 0)
    }
}
