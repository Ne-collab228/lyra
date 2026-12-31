package com.volna.music.domain

import com.volna.music.data.innertube.InnertubeHttpException
import com.volna.music.domain.model.AlbumRef
import com.volna.music.domain.model.Album
import com.volna.music.domain.model.AlbumSummary
import com.volna.music.domain.model.Artist
import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.BrowseEndpoint
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.Page
import com.volna.music.domain.model.Playlist
import com.volna.music.domain.model.Section
import com.volna.music.domain.model.Track
import com.volna.music.ui.di.DemoMusicRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

private val me = ArtistRef("UC1", "Артист")

private fun t(id: String, title: String, sec: Int = 180, album: String? = null, artists: List<ArtistRef> = listOf(me)) =
    Track(id, title, artists, album?.let { AlbumRef(it, it) }, sec * 1000L)

class ArtistCatalogTest {

    private fun titles(tracks: List<Track>) = tracks.map { it.videoId }

    @Test fun duplicatesKeepTheOldestAndVersionsStay() {
        val list = listOf(
            DatedTrack(t("album", "Песня", 181), 0.0, 0),
            DatedTrack(t("slowed", "Песня (Slowed)", 181), 0.0, 1),
            DatedTrack(t("super", "Песня (Super Slowed)", 181), 0.0, 2),
            DatedTrack(t("single", "ПЕСНЯ", 180), 5.0, 3),
            DatedTrack(t("single", "ПЕСНЯ", 180), 6.0, 4),
            DatedTrack(t("long", "песня", 200), 7.0, 5),
            DatedTrack(t("other", "Песня", 180, artists = listOf(me, ArtistRef(null, "Гость"))), 8.0, 6),
        )
        assertEquals(listOf("slowed", "super", "single", "long", "other"), dedupeTracks(list).map { it.track.videoId })
    }

    @Test fun sameTitleInsideOneReleaseIsNotMerged() {
        val list = listOf(DatedTrack(t("a", "Интро"), 0.0, 0), DatedTrack(t("b", "Интро"), 0.0, 1))
        assertEquals(2, dedupeTracks(list).size)
    }

    @Test fun clipVersionFromSongsIsMergedIntoAlbumTrack() {
        val list = listOf(
            DatedTrack(t("album", "Песня", 180), 0.0, 0),
            DatedTrack(t("clip", "Песня", 181), 0.0, 1, fromSongs = true),
        )
        assertEquals(listOf("album"), dedupeTracks(list).map { it.track.videoId })
    }

    @Test fun songFromSongsReplacesTheClipRowOfTheSameAlbum() {
        val clip = t("clip", "Песня", 180, album = "r0").copy(isVideo = true)
        val out = dedupeTracks(listOf(DatedTrack(clip, 0.0, 0), DatedTrack(t("song", "Песня", 181, album = "r0"), 0.0, 1, fromSongs = true)))
        assertEquals(listOf("song"), out.map { it.track.videoId })
        assertTrue(!out.single().track.isVideo && out.single().order == 0)

        val other = dedupeTracks(listOf(DatedTrack(clip, 0.0, 0), DatedTrack(t("single", "Песня", 181, album = "r1"), 0.0, 1, fromSongs = true)))
        assertEquals("песня другого выпуска клип не заменяет", listOf("clip"), other.map { it.track.videoId })
    }

    @Test fun downloadedClipRowIsNotReplacedByTheSong() {
        val clip = t("clip", "Песня", 180, album = "r0").copy(isVideo = true)
        val list = listOf(DatedTrack(clip, 0.0, 0), DatedTrack(t("song", "Песня", 181, album = "r0"), 0.0, 1, fromSongs = true))
        assertEquals(listOf("clip"), dedupeTracks(list, setOf("clip")).map { it.track.videoId })
        assertEquals(listOf("song"), dedupeTracks(list, setOf("clip", "song")).map { it.track.videoId })
    }

    @Test fun swappedSongShowsUpInTheShownList() = runTest {
        val cache = ArtistCatalogCache()
        val clip = t("clip", "Песня", 180, album = "r0").copy(isVideo = true)
        val song = t("song", "Песня", 180, album = "r0")
        cache.entry("UC1").state.value = ArtistCatalog(albums = mapOf("r0" to listOf(clip), "r1" to listOf(t("x", "Другая"))), songs = listOf(clip))
        var asked = 0
        val music = object : MusicRepository by DemoMusicRepository() {
            override suspend fun songFor(track: Track): Track {
                asked++
                if (track.videoId == "broken") throw java.io.IOException("нет сети")
                return track.playingSong(song)
            }
        }
        val songs = ClipSongs(music, cache)
        assertEquals("song", songs.songFor(clip).videoId)
        val shown = cache.entry("UC1").state.value
        assertEquals(listOf("song"), shown.albums.getValue("r0").map { it.videoId })
        assertEquals(listOf("song"), shown.songs!!.map { it.videoId })
        assertEquals(listOf("x"), shown.albums.getValue("r1").map { it.videoId })

        assertEquals("не клип — не спрашиваем", song, songs.songFor(song))
        assertEquals("клип без выпуска — не спрашиваем", "v", songs.songFor(clip.copy(videoId = "v", album = null)).videoId)
        assertEquals(1, asked)
        assertEquals("сбой оставляет клип", "broken", songs.songFor(clip.copy(videoId = "broken")).videoId)
    }

    @Test fun sortsByReleaseKeepingAlbumOrder() {
        val list = listOf(
            DatedTrack(t("n1", "Ёлка"), 0.0, 0), DatedTrack(t("n2", "Яблоко"), 0.0, 1),
            DatedTrack(t("o1", "Ежик"), 1.0, 2), DatedTrack(t("o2", "Апрель"), 1.0, 3),
            DatedTrack(t("x", "Жук"), null, 4),
        )
        assertEquals(listOf("n1", "n2", "o1", "o2", "x"), titles(sortTracks(list, TrackSort.NEWEST)))
        assertEquals(listOf("o1", "o2", "n1", "n2", "x"), titles(sortTracks(list, TrackSort.OLDEST)))
        // русский порядок: ё рядом с е, а не после я
        assertEquals(listOf("o2", "o1", "n1", "x", "n2"), titles(sortTracks(list, TrackSort.ALPHABET)))
    }

    /** Выпуски r0 (новый) … rN, постранично по [pageSize]. */
    private class Music(val count: Int = 10, val pageSize: Int = 4) : MusicRepository by DemoMusicRepository() {
        val albumCalls = AtomicInteger()
        val running = AtomicInteger()
        @Volatile var peak = 0
        val broken = HashSet<String>()
        @Volatile var blocked: (Int) -> Boolean = { false }
        val songCalls = AtomicInteger()
        var gate: CompletableDeferred<Unit>? = null

        private fun summary(i: Int) = AlbumSummary("r$i", "Выпуск $i", listOf(me), (2026 - i).toString())

        private suspend fun <T> tracked(block: suspend () -> T): T {
            val now = running.incrementAndGet()
            synchronized(this) { if (now > peak) peak = now }
            try {
                delay(10)
                return block()
            } finally {
                running.decrementAndGet()
            }
        }

        override suspend fun artist(id: String): Artist = tracked {
            Artist(
                id, "Артист",
                sections = listOf(
                    Section("Песни", null, listOf(BrowseItem.TrackItem(t("s0", "Хит"))), BrowseEndpoint("VLsongs")),
                ),
            )
        }

        override suspend fun playlist(id: String, continuation: String?): Playlist = tracked {
            songCalls.incrementAndGet()
            if (continuation == null) Playlist(id, "Песни", tracks = listOf(t("t0", "Трек 0", album = "r0")), continuation = "2")
            else Playlist(id, "", tracks = listOf(t("feat", "Фит", album = "чужой"), t("s0", "Хит")))
        }

        override suspend fun artistReleases(artistId: String, continuation: String?): Page<AlbumSummary> = tracked {
            val from = continuation?.toInt() ?: 0
            val to = minOf(from + pageSize, count)
            Page((from until to).map(::summary), if (to < count) "$to" else null)
        }

        override suspend fun album(id: String): Album = tracked {
            if (id == "чужой") return@tracked Album(id, null, "Чужой", emptyList(), "2024", tracks = emptyList())
            albumCalls.incrementAndGet()
            if (id == "r5") gate?.await()
            if (id in broken) throw java.io.IOException("нет сети")
            val n = id.drop(1).toInt()
            if (blocked(n)) throw InnertubeHttpException(429, "")
            Album(id, null, id, listOf(me), tracks = listOf(t("t$n", "Трек $n")))
        }
    }

    @Test fun loadsEverythingFourAtATimeAndPlacesForeignSongByYear() = runTest {
        val music = Music()
        val state = MutableStateFlow(ArtistCatalog())
        ArtistCatalogLoader(music).load("UC1", state)
        val c = state.value
        assertTrue(c.finished)
        assertEquals(10, c.loadedReleases)
        assertEquals("Артист", c.artistName)
        assertTrue("пик ${music.peak}", music.peak in 2..4)
        // «Фит» вышел в 2024 на чужом альбоме: после своих выпусков 2024 года (r2), перед 2023-м; «Хит» без даты в конце
        assertEquals(
            listOf("t0", "t1", "t2", "feat", "t3", "t4", "t5", "t6", "t7", "t8", "t9", "s0"),
            sortTracks(c.datedTracks(), TrackSort.NEWEST).map { it.videoId },
        )
    }

    @Test fun failedReleaseIsReportedAndRetried() = runTest {
        val music = Music()
        music.broken += "r3"
        val state = MutableStateFlow(ArtistCatalog())
        val loader = ArtistCatalogLoader(music)
        loader.load("UC1", state)
        assertEquals(setOf("r3"), state.value.failed)
        assertTrue(state.value.datedTracks().any { it.track.videoId == "t9" })

        music.broken.clear()
        state.value = state.value.copy(finished = false)
        loader.load("UC1", state)
        assertTrue(state.value.failed.isEmpty())
        assertEquals("повторяется только неудавшийся выпуск", 11, music.albumCalls.get())
    }

    @Test fun releasesLoadInBatches() = runTest {
        val music = Music(count = 450, pageSize = 100)
        val state = MutableStateFlow(ArtistCatalog())
        val loader = ArtistCatalogLoader(music)
        loader.load("UC1", state)
        assertEquals(450, state.value.releases.size)
        assertEquals(200, music.albumCalls.get())
        assertEquals(200, state.value.loadedReleases)
        assertTrue(state.value.failed.isEmpty())
        assertTrue(state.value.datedTracks().none { it.track.videoId == "t200" })

        state.value = state.value.copy(limit = state.value.limit + RELEASE_BATCH, finished = false)
        assertTrue("«Песни» не пропадают на время догрузки", state.value.datedTracks().any { it.track.videoId == "s0" })
        loader.load("UC1", state)
        assertEquals(400, music.albumCalls.get())
        state.value = state.value.copy(limit = state.value.limit + RELEASE_BATCH, finished = false)
        loader.load("UC1", state)
        assertEquals(450, music.albumCalls.get())
        assertEquals(450, state.value.loadedReleases)
    }

    @Test fun refusalsStopLoadingAndRetryContinues() = runTest {
        val music = Music(count = 60, pageSize = 100)
        music.blocked = { it >= 10 }
        val state = MutableStateFlow(ArtistCatalog())
        val loader = ArtistCatalogLoader(music)
        loader.load("UC1", state)
        assertTrue(state.value.stopped && state.value.finished)
        assertEquals(10, state.value.loadedReleases)
        assertEquals(50, state.value.failed.size)
        // пять отказов и те запросы, что уже были в пути
        assertTrue("запросов ${music.albumCalls.get()}", music.albumCalls.get() <= 10 + 5 + 3)
        assertEquals("«Песни» после остановки не спрашиваем", 0, music.songCalls.get())

        music.blocked = { false }
        state.value = state.value.copy(finished = false)
        loader.load("UC1", state)
        assertTrue(!state.value.stopped && state.value.failed.isEmpty())
        assertEquals(60, state.value.loadedReleases)
        assertTrue(music.songCalls.get() > 0)
    }

    @Test fun scatteredRefusalsDoNotStop() = runTest {
        val music = Music(count = 60, pageSize = 100)
        music.blocked = { it % 7 == 0 }
        val state = MutableStateFlow(ArtistCatalog())
        ArtistCatalogLoader(music).load("UC1", state)
        assertTrue(!state.value.stopped)
        assertEquals(60, music.albumCalls.get())
    }

    @Test fun cancelStopsAndReopenContinuesFromMemory() = runTest {
        val music = Music()
        music.gate = CompletableDeferred()
        val state = MutableStateFlow(ArtistCatalog())
        val loader = ArtistCatalogLoader(music)
        val job = launch { loader.load("UC1", state) }
        state.first { it.albums.size == 9 }
        // r5 ещё грузится: показано только непрерывное начало списка
        assertEquals(listOf("t0", "t1", "t2", "t3", "t4"), state.value.datedTracks().map { it.track.videoId })
        job.cancel()
        job.join()
        assertTrue(!state.value.finished && state.value.failed.isEmpty())

        music.gate = null
        loader.load("UC1", state)
        assertTrue(state.value.finished)
        assertEquals(11, music.albumCalls.get())
        loader.load("UC1", state)
        assertEquals("готовое берётся из памяти", 11, music.albumCalls.get())
    }
}
