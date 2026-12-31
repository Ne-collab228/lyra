package com.volna.music.data.stats

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.volna.music.domain.DownloadItem
import com.volna.music.domain.DownloadStatus
import com.volna.music.domain.PlaybackEvent
import com.volna.music.domain.PlaybackEventBusImpl
import com.volna.music.domain.QueueSource
import com.volna.music.domain.WaveSeed
import com.volna.music.domain.model.AudioQuality
import com.volna.music.domain.model.AlbumRef
import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.Track
import com.volna.music.ui.FakeDownloads
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** Запись в настоящую Room-базу (в памяти): офлайн, порог, события волны, новые исполнители, сброс, экспорт. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StatsRecorderTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: StatsDatabase
    private lateinit var recorder: StatsRecorder
    private lateinit var repo: StatsRepository
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val tagsByTrack = HashMap<String, List<String>>()

    private val a = Track(
        "a", "Приливы", listOf(ArtistRef("A1", "Северный Берег"), ArtistRef(null, "Гость")),
        AlbumRef("al", "Альбом"), 200_000, "http://cover/a",
    )
    private val b = Track("b", "Другой", listOf(ArtistRef("B1", "Другой артист")), durationMs = 200_000)
    private val wave = QueueSource.Wave(WaveSeed.MyWave)

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, StatsDatabase::class.java).allowMainThreadQueries().build()
        recorder = StatsRecorder(
            db.dao(), object : TrackTagsProvider { override suspend fun tagsFor(videoId: String) = tagsByTrack[videoId].orEmpty() },
            PlaybackEventBusImpl(), FakeDownloads(), scope,
        )
        val noNetwork = object : com.volna.music.domain.NetworkMonitor {
            override val isOnline = kotlinx.coroutines.flow.MutableStateFlow(false)
            override val isWifi = kotlinx.coroutines.flow.MutableStateFlow(false)
        }
        val noSettings = object : com.volna.music.domain.SettingsRepository {
            override val settings = kotlinx.coroutines.flow.MutableStateFlow(com.volna.music.domain.AppSettings())
            override suspend fun update(transform: (com.volna.music.domain.AppSettings) -> com.volna.music.domain.AppSettings) = Unit
        }
        val genres = GenreService(
            { emptyList() }, kotlinx.coroutines.flow.emptyFlow(), noSettings, noNetwork, { _, _ -> GenreAnswer.Unknown },
            GenreCache(java.io.File(context.cacheDir, "genres-test.json")), kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
        )
        repo = StatsRepository(db.dao(), recorder, context, genres)
    }

    @After fun tearDown() { scope.cancel(); db.close() }

    private fun snap(t: Track, played: Long, source: QueueSource? = null, offline: Boolean = false, id: String = "id-${t.videoId}", at: Long = System.currentTimeMillis()) =
        ListenSnapshot(id, t, source, at, played, t.durationMs ?: 0, offline)

    private suspend fun all() = db.dao().allListens()

    @Test fun `offline listen of a downloaded track is recorded with all metadata`() = runBlocking {
        tagsByTrack["a"] = listOf("genre:indie_pop", "mood:calm")
        recorder.write(snap(a, 190_000, QueueSource.Downloads, offline = true), finished = true, outcome = ListenOutcome.COMPLETED)
        val l = all().single().toRecord()
        assertTrue(l.offline)
        assertEquals(StatsSource.DOWNLOADS, l.source)
        assertEquals(190_000, l.playedMs)
        assertTrue(l.counted)
        assertEquals(ListenOutcome.COMPLETED, l.outcome)
        assertEquals(listOf(StatsArtist("A1", "Северный Берег"), StatsArtist(null, "Гость")), l.artists)
        assertEquals("Альбом", l.albumTitle)
        assertEquals("http://cover/a", l.thumbnailUrl)
        assertEquals(200_000, l.durationMs)
        assertEquals(listOf("genre:indie_pop", "mood:calm"), l.tags)
    }

    @Test fun `threshold 30 seconds or half of the track`() = runBlocking {
        recorder.write(snap(a, 29_000, id = "1"), true, ListenOutcome.SKIPPED)
        recorder.write(snap(a, 30_000, id = "2"), true, ListenOutcome.SKIPPED)
        val short = b.copy(videoId = "s", durationMs = 40_000)
        recorder.write(snap(short, 20_000, id = "3"), true, ListenOutcome.SKIPPED)
        recorder.write(snap(short, 19_000, id = "4"), true, ListenOutcome.SKIPPED)
        assertEquals(listOf(false, true, true, false), all().sortedBy { it.id }.map { it.counted })
    }

    @Test fun `accidental touches under a second are not stored but short real listens are`() = runBlocking {
        recorder.write(snap(a, 500, id = "x"), true, ListenOutcome.SKIPPED)
        assertTrue(all().isEmpty())
        recorder.write(snap(a, 3_000, id = "y"), true, ListenOutcome.SKIPPED)
        assertEquals(1, all().size)
    }

    @Test fun `checkpoint is replaced by the final record with the same id`() = runBlocking {
        recorder.write(snap(a, 20_000, id = "s"), finished = false, outcome = ListenOutcome.SKIPPED)
        assertFalse(all().single().finished)
        recorder.write(snap(a, 95_000, id = "s"), finished = true, outcome = ListenOutcome.COMPLETED)
        val l = all().single()
        assertTrue(l.finished); assertEquals(95_000, l.playedMs)
    }

    @Test fun `new artist through the wave is recorded once and only for wave listens`() = runBlocking {
        recorder.write(snap(a, 100_000, wave, id = "1"), true, ListenOutcome.COMPLETED)            // A1 и «Гость» — новые
        recorder.write(snap(a, 100_000, wave, id = "2"), true, ListenOutcome.COMPLETED)            // уже слышали
        recorder.write(snap(b, 100_000, QueueSource.Search, id = "3"), true, ListenOutcome.COMPLETED) // B1 впервые, но не через волну
        recorder.write(snap(b, 100_000, wave, id = "4"), true, ListenOutcome.COMPLETED)            // B1 не новый
        val c = b.copy(videoId = "c", artists = listOf(ArtistRef("C1", "Третий")))
        recorder.write(snap(c, 10_000, wave, id = "5"), true, ListenOutcome.SKIPPED)               // не засчитан — исполнитель не «услышан»
        val events = db.dao().allWaveEvents().filter { it.type == "NEW_ARTIST" }
        assertEquals(setOf("A1", "n:гость"), events.map { it.artistKey }.toSet())
        assertEquals(2, events.size)
    }

    @Test fun `likes playlist adds and downloads from the wave are counted`() = runBlocking {
        recorder.write(snap(a, 100_000, wave, id = "1"), true, ListenOutcome.COMPLETED) // a звучал из волны
        // лайк текущего трека из волны
        recorder.onBusEvent(PlaybackEvent.Started(b, wave))
        recorder.onBusEvent(PlaybackEvent.Liked(b, wave))
        // лайк позже, из другого места, трека, который пришёл из волны
        recorder.onBusEvent(PlaybackEvent.Liked(a, QueueSource.Liked))
        recorder.onBusEvent(PlaybackEvent.AddedToPlaylist(a, QueueSource.Other))
        // лайк трека, не связанного с волной
        val other = Track("zzz", "Чужой")
        recorder.onBusEvent(PlaybackEvent.Liked(other, QueueSource.Search))
        recorder.onBusEvent(PlaybackEvent.AddedToPlaylist(other, QueueSource.Search))
        // скачивание: QUEUED → DONE для трека из волны и для чужого; уже скачанное при запуске не считается
        fun item(t: Track, s: DownloadStatus) = DownloadItem(t, s, quality = AudioQuality.HIGH)
        recorder.onDownloads(listOf(item(a, DownloadStatus.DOWNLOADING), item(other, DownloadStatus.DOWNLOADING), item(Track("old", "Старое"), DownloadStatus.DONE)))
        recorder.onDownloads(listOf(item(a, DownloadStatus.DONE), item(other, DownloadStatus.DONE), item(Track("old", "Старое"), DownloadStatus.DONE)))
        recorder.onDownloads(listOf(item(a, DownloadStatus.DONE))) // повтор — не считается второй раз
        val events = db.dao().allWaveEvents()
        assertEquals(listOf("b", "a"), events.filter { it.type == "LIKE" }.map { it.videoId })
        assertEquals(listOf("a"), events.filter { it.type == "ADD_TO_PLAYLIST" }.map { it.videoId })
        assertEquals(listOf("a"), events.filter { it.type == "DOWNLOAD" }.map { it.videoId })
    }

    @Test fun `bus events reach the recorder through the real queue`() = runBlocking {
        val bus = PlaybackEventBusImpl()
        val r = StatsRecorder(db.dao(), object : TrackTagsProvider { override suspend fun tagsFor(videoId: String) = emptyList<String>() }, bus, FakeDownloads(), scope)
        kotlinx.coroutines.delay(100) // подписка стартует асинхронно
        bus.emit(PlaybackEvent.Started(a, wave))
        bus.emit(PlaybackEvent.Liked(a, wave))
        r.finish(snap(a, 60_000, wave), ListenOutcome.COMPLETED)
        r.flush()
        assertEquals(1, db.dao().allListens().size)
        assertEquals(1, db.dao().allWaveEvents().count { it.type == "LIKE" })
    }

    @Test fun `report from the database matches aggregator and works without any network or account`() = runBlocking {
        val day = System.currentTimeMillis()
        recorder.write(snap(a, 150_000, wave, offline = true, id = "1", at = day), true, ListenOutcome.COMPLETED)
        recorder.write(snap(b, 40_000, QueueSource.Playlist("p"), id = "2", at = day), true, ListenOutcome.SKIPPED)
        val r = repo.report(StatsPeriod.current(PeriodKind.MONTH)).first()
        assertEquals(190_000, r.totalPlayedMs)
        assertEquals(2, r.plays)
        assertEquals(150_000, r.offlinePlayedMs)
        assertEquals(150_000, r.wave.playedMs)
        assertTrue(repo.hasData.first())
    }

    @Test fun `reset wipes listens wave events and seen artists`() = runBlocking {
        recorder.write(snap(a, 100_000, wave, id = "1"), true, ListenOutcome.COMPLETED)
        recorder.onBusEvent(PlaybackEvent.Liked(a, wave))
        recorder.reset()
        assertTrue(db.dao().allListens().isEmpty()); assertTrue(db.dao().allWaveEvents().isEmpty())
        // после сброса исполнитель снова «новый»
        recorder.write(snap(a, 100_000, wave, id = "2"), true, ListenOutcome.COMPLETED)
        assertEquals(2, db.dao().allWaveEvents().count { it.type == "NEW_ARTIST" })
    }

    @Test fun `export csv and json contain every listen and escape text`() = runBlocking {
        val tricky = Track("t", "Название, с \"кавычками\"", listOf(ArtistRef("T", "=SUM(A1)")), durationMs = 100_000)
        recorder.write(snap(tricky, 60_000, QueueSource.Search, id = "1", at = 1_700_000_000_000L), true, ListenOutcome.COMPLETED)
        recorder.write(snap(a, 100_000, wave, id = "2", at = 1_700_000_100_000L), true, ListenOutcome.COMPLETED)
        val csv = repo.export(StatsExportFormat.CSV).readText()
        val lines = csv.trim().lines()
        assertEquals(3, lines.size)
        assertTrue(lines[0].startsWith("started_at,video_id,title"))
        assertTrue(lines[1].contains("\"Название, с \"\"кавычками\"\"\""))
        assertTrue(lines[1].contains("'=SUM(A1)"))
        val json = repo.export(StatsExportFormat.JSON).readText()
        assertTrue(json.contains("\"videoId\": \"t\"") && json.contains("\"playedMs\": 100000"))
        assertEquals(LocalDate.of(2023, 11, 14), java.time.Instant.ofEpochMilli(1_700_000_000_000L).atZone(java.time.ZoneOffset.UTC).toLocalDate())
    }
}
