package com.volna.music.data.innertube

import com.volna.music.data.lyrics.LrcLib
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.CorrectedDurations
import com.volna.music.domain.KeptDownloads
import com.volna.music.domain.ReplacedClips
import com.volna.music.domain.model.Account
import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.Track
import com.volna.music.domain.songsInsteadOfClips
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

/**
 * Альбом, где вместо песен стоят клипы. Фикстуры — гостевые ответы YouTube Music без служебных полей:
 * страница выпуска (`album_clips.json`, все строки OMV) и плейлист того же выпуска (`album_clips_playlist.json`, ATV).
 */
class AlbumSongsTest {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val clipIds = listOf("rqN8JYBsGhc", "BQZpUadYHLo", "XMxXVC38XJI", "s0uoxrCSeak", "SBkxBNDOffo")
    private val songIds = listOf("Pmx5JQfWGEw", "7-1t7ALtPuc", "ncDnG4753Ps", "FDqfS_MTwZI", "YT4vt8X7CyY")
    private val albumId = "MPREb_4INSxYbeyAs"
    private val playlistBrowse = "VLOLAK5uy_lEPQpEZ7IP9x7HaWAUCrM9FhjEnWYrBrc"

    private val browsed = ArrayList<String>()
    private var album = Fixtures.text("album_clips.json")
    private var playlist: () -> Pair<Int, String> = { 200 to Fixtures.text("album_clips_playlist.json") }
    private var lrclib: (String) -> String = { "[]" }
    private var youtubeSynced = false
    private var youtubeTab = true

    @Before fun setUp() {
        InnertubeLog.sink = { _, _, _ -> }
    }

    private class Auth(logged: Boolean) : AuthRepository {
        override val state: StateFlow<AuthState> = MutableStateFlow(if (logged) AuthState.LoggedIn(Account("T")) else AuthState.Guest)
        override suspend fun completeLogin(cookies: String) = Unit
        override suspend fun logout() = Unit
        override suspend fun availableAccounts() = emptyList<Account>()
        override suspend fun selectAccount(account: Account) = Unit
        override suspend fun authHeaders(origin: String) = emptyMap<String, String>()
        override suspend fun visitorData() = "V"
    }

    private fun repo(logged: Boolean = false): InnertubeMusicRepository {
        val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            val req = chain.request()
            val (code, text) = if (req.url.host == "lrclib.net") {
                200 to lrclib(req.url.toString())
            } else {
                val buf = Buffer()
                req.body!!.writeTo(buf)
                val body = json.parseToJsonElement(buf.readUtf8()).jsonObject
                val id = body["browseId"]?.jsonPrimitive?.content
                val timed = req.header("X-YouTube-Client-Name") != "67"
                when {
                    req.url.encodedPath.endsWith("/next") -> 200 to if (youtubeTab) NEXT else "{}"
                    id == albumId -> { browsed += id; 200 to album }
                    id == playlistBrowse -> { browsed += id; playlist() }
                    timed -> 200 to if (youtubeSynced) SYNCED else "{}"
                    else -> 200 to PLAIN
                }
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("m")
                .body(text.toResponseBody("application/json".toMediaType())).build()
        }).build()
        val auth = Auth(logged)
        val client = InnertubeClient(http, json, auth, InnertubeConfig(gl = "RU", retryBaseDelayMs = 1))
        return InnertubeMusicRepository(client, auth, null, LrcLib(http, json))
    }

    // ───────── страница выпуска ─────────

    @Test fun album_plays_songs_with_one_extra_request() = runBlocking {
        val repo = repo()
        val raw = repo.album(albumId)
        assertEquals(clipIds, raw.tracks.map { it.videoId })
        assertTrue(raw.tracks.all { it.isVideo })
        assertEquals("сам по себе выпуск лишних запросов не делает", listOf(albumId), browsed)

        val songs = repo.withSongs(raw)
        assertEquals(songIds, songs.tracks.map { it.videoId })
        assertTrue(songs.tracks.none { it.isVideo })
        assertEquals(raw.tracks.map { it.title }, songs.tracks.map { it.title })
        assertEquals(raw.tracks.map { it.durationMs }, songs.tracks.map { it.durationMs })
        assertTrue(songs.tracks.all { it.album?.id == albumId })
        assertEquals(listOf(albumId, playlistBrowse), browsed)

        repo.withSongs(repo.album(albumId))
        assertEquals("песни выпуска спрашиваем один раз", 1, browsed.count { it == playlistBrowse })
    }

    @Test fun album_without_clips_asks_nothing_more() = runBlocking {
        album = album.replace("MUSIC_VIDEO_TYPE_OMV", "MUSIC_VIDEO_TYPE_ATV")
        val repo = repo()
        val raw = repo.album(albumId)
        assertEquals(raw, repo.withSongs(raw))
        assertEquals(listOf(albumId), browsed)
    }

    @Test fun failed_or_truncated_playlist_keeps_the_album_and_is_asked_again() = runBlocking {
        val repo = repo()
        val raw = repo.album(albumId)
        val whole = Fixtures.text("album_clips_playlist.json")
        val answers: List<() -> Pair<Int, String>> = listOf(
            { throw IOException("нет сети") }, { 403 to "{}" }, { 200 to "{}" }, { 200 to whole.substring(0, whole.length / 2) },
        )
        for (answer in answers) {
            playlist = answer
            assertEquals(raw, repo.withSongs(raw))
        }
        playlist = { 200 to whole }
        assertEquals(songIds, repo.withSongs(raw).tracks.map { it.videoId })
    }

    // ───────── правила пары ─────────

    private fun clip(id: String, title: String, sec: Int) = Track(id, title, durationMs = sec * 1000L, isVideo = true)
    private fun song(id: String, title: String, sec: Int) = Track(id, title, durationMs = sec * 1000L)

    @Test fun pairs_need_the_same_title_length_and_place() {
        val rows = listOf(clip("c1", "Раз", 100), clip("c2", "Два", 200), clip("c3", "Три", 300))
        fun ids(songs: List<Track>) = songsInsteadOfClips(rows, songs).map { it.videoId }
        assertEquals(listOf("s1", "s2", "s3"), ids(listOf(song("s1", "РАЗ", 101), song("s2", "Два ", 198), song("s3", "Три", 300))))
        assertEquals("другое название", listOf("c1", "s2", "s3"), ids(listOf(song("s1", "Раз (Remix)", 100), song("s2", "Два", 200), song("s3", "Три", 300))))
        assertEquals("другая длина", listOf("s1", "c2", "s3"), ids(listOf(song("s1", "Раз", 100), song("s2", "Два", 203), song("s3", "Три", 300))))
        assertEquals("порядок другой", listOf("c1", "c2", "s3"), ids(listOf(song("s2", "Два", 200), song("s1", "Раз", 100), song("s3", "Три", 300))))
        assertEquals("в плейлисте пропуск", listOf("s1", "c2", "s3"), ids(listOf(song("s1", "Раз", 100), song("s3", "Три", 300))))
        assertEquals("обрезанный список", listOf("s1", "c2", "c3"), ids(listOf(song("s1", "Раз", 100))))
        assertEquals("в плейлисте тоже клипы", listOf("c1", "c2", "c3"), ids(rows.map { it.copy(videoId = "x" + it.videoId) }))
        assertEquals("пусто", listOf("c1", "c2", "c3"), ids(emptyList()))
    }

    @Test fun rows_without_clips_or_length_stay() {
        val rows = listOf(song("a", "Раз", 100), Track("c", "Два", isVideo = true))
        assertEquals(rows, songsInsteadOfClips(rows, listOf(song("s1", "Раз", 100), song("s2", "Два", 200))))
    }

    // ───────── скачанное и известный клип ─────────

    @Test fun downloaded_clip_row_stays_until_the_song_is_downloaded_too() = runBlocking {
        val repo = repo()
        val raw = repo.album(albumId)
        KeptDownloads.ids = { setOf(clipIds[2]) }
        try {
            val kept = repo.withSongs(raw).tracks
            assertEquals(raw.tracks[2], kept[2])
            assertEquals(songIds.toMutableList().also { it[2] = clipIds[2] }, kept.map { it.videoId })
            assertEquals("плеер тоже берёт скачанный клип", raw.tracks[2], repo.songFor(raw.tracks[2]))

            KeptDownloads.ids = { setOf(clipIds[2], songIds[2]) }
            assertEquals(songIds, repo.withSongs(raw).tracks.map { it.videoId })
        } finally {
            KeptDownloads.ids = { emptySet() }
        }
    }

    @Test fun replaced_clip_is_remembered_for_the_song() = runBlocking {
        ReplacedClips.clear()
        val repo = repo()
        repo.withSongs(repo.album(albumId))
        assertEquals(clipIds, songIds.map { ReplacedClips.clipOf(it) })
    }

    // ───────── «Все треки»: перед воспроизведением ─────────

    @Test fun clip_from_an_opened_release_becomes_a_song_only_when_asked() = runBlocking {
        val repo = repo()
        val stranger = Track("XMxXVC38XJI", "ПОВОД", album = com.volna.music.domain.model.AlbumRef(albumId, "ALISHER"), isVideo = true)
        assertEquals("выпуск не открывали — запросов нет", stranger, repo.songFor(stranger))
        assertTrue(browsed.isEmpty())

        val raw = repo.album(albumId)
        val row = raw.tracks[2]
        assertEquals("клип не из выпуска (из поиска) остаётся клипом", row.copy(album = null), repo.songFor(row.copy(album = null)))
        assertEquals(listOf(albumId), browsed)
        val song = repo.songFor(row)
        assertEquals("ncDnG4753Ps", song.videoId)
        assertFalse(song.isVideo)
        assertEquals(row.title, song.title)
        repo.songFor(raw.tracks[0])
        assertEquals(listOf(albumId, playlistBrowse), browsed)
    }

    // ───────── текст для клипа другой длины ─────────

    private fun lrc(duration: Int) =
        """[{"trackName":"Чёрный Русский","artistName":"Артист","duration":$duration.0,"syncedLyrics":"[00:10.00] раз\n[00:20.00] два"}]"""

    private val longClip = Track("clip-long", "Чёрный Русский", listOf(ArtistRef(null, "Артист")), durationMs = 329_000, isVideo = true)

    @Test fun song_timings_are_not_shown_as_synced_for_a_longer_clip() = runBlocking {
        CorrectedDurations.note(longClip.videoId, 141_000)
        youtubeSynced = true
        lrclib = { lrc(141) }
        val shown = repo(logged = true).lyrics(longClip).toList().last()!!
        assertEquals("plain text", shown.text)
        assertNull(shown.synced)

        val same = repo(logged = true).lyrics(longClip.copy(videoId = "clip-same")).toList().last()!!
        assertTrue("длина не менялась — тайминги YouTube как раньше", !same.synced.isNullOrEmpty())
    }

    @Test fun without_youtube_text_the_song_text_is_shown_without_timings() = runBlocking {
        CorrectedDurations.note("clip-plain", 141_000)
        lrclib = { lrc(141) }
        val repo = repo()
        youtubeTab = false // у YouTube нет ничего
        val shown = repo.lyrics(longClip.copy(videoId = "clip-plain")).toList()
        assertEquals("раз\nдва", shown.last()!!.text)
        assertNull(shown.last()!!.synced)
    }

    private companion object {
        const val PLAIN = """{"musicDescriptionShelfRenderer":{"description":{"runs":[{"text":"plain text"}]}}}"""
        const val SYNCED = """{"timedLyricsData":[{"lyricLine":"one","cueRange":{"startTimeMilliseconds":"1200"}},{"lyricLine":"two","cueRange":{"startTimeMilliseconds":"4200"}}]}"""
        const val NEXT = """{"tabs":[{"tabRenderer":{"endpoint":{"browseEndpoint":{"browseId":"MPLYt_x"}}}}]}"""
    }
}
