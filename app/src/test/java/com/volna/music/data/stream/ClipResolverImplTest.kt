package com.volna.music.data.stream

import com.volna.music.data.innertube.InnertubeHttpException
import com.volna.music.domain.ClipCheck
import com.volna.music.domain.ClipSegment
import com.volna.music.domain.ReplacedClips
import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.Track
import com.volna.music.player.source.HttpStatusException
import com.volna.music.player.source.RangeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class ClipResolverImplTest {
    private var now = 1_000_000L
    private var logged = false
    private var metered = false
    private val calls = mutableListOf<String>()
    private var watches = 0
    private var searches = 0
    private val queries = mutableListOf<String>()
    private var foundFor: (String) -> JsonElement? = { found }
    private var aligner: ClipAligner? = null
    private var songAudio: (String) -> RangeSource? = { RangeSource("https://g/song") }
    private val aligned = mutableListOf<Pair<String, String>>()

    private fun ClipCheck.shown() = (this as ClipCheck.Show).stream
    private var watch: suspend (String) -> JsonElement = { ClipJson.next(ClipJson.single(it, ClipTypes.ATV)) }
    private var found: JsonElement? = null
    private var players: suspend (String, String) -> ParsedPlayer? = { _, _ -> ok() }
    private var probeOk: (String) -> Boolean = { true }
    private var probeStatus: ProbeResult? = null
    private var probes = 0
    private var playerHttp = 200
    private var newPipe: NewPipeFetcher = NewPipeFetcher { calls += "np"; throw IOException("np off") }
    private var fresh = false
    private var awaitAudio: suspend (String) -> Unit = {}

    private val catalog = object : ClipCatalog {
        override suspend fun watch(videoId: String): JsonElement {
            watches++
            return this@ClipResolverImplTest.watch(videoId)
        }

        override suspend fun searchVideos(query: String): JsonElement? {
            searches++
            queries += query
            return foundFor(query)
        }
    }

    private fun video(itag: Int = 136, bitrate: Int = 900_000) = PlayerFormat(
        itag, "video/mp4; codecs=\"avc1.64001F\"", "https://g/$itag?expire=${4_000_000L}", averageBitrate = bitrate,
        contentLength = 5_000_000, width = 1280, height = 720, fps = 25,
    )

    private fun ok(vararg formats: PlayerFormat = arrayOf(video()), durationMs: Long? = 200_000) =
        ParsedPlayer("OK", null, formats.toList(), 21_540, durationMs, null, null, null, false, false, null)

    private fun status(s: String) = ParsedPlayer(s, null, emptyList(), null, null, null, null, null, false, false, null)

    private fun resolver(timeoutMs: Long = 25_000) = ClipResolverImpl(
        catalog = catalog,
        player = { v, id ->
            calls += "$id:${v.key}"
            val p = players(v.key, id)
            PlayerCallResult(if (p == null) 0 else playerHttp, p.takeIf { playerHttp == 200 }, if (p == null) "IOException" else null)
        },
        freshPlayer = if (fresh) PlayerFetcher { v, id -> calls += "$id:fresh"; PlayerCallResult(200, ok(), null) } else null,
        newPipe = { newPipe.fetch(it) },
        probe = { url, _, _ ->
            probes++
            probeStatus ?: if (probeOk(url + "|" + calls.last())) ProbeResult.OK else ProbeResult.TAIL_REFUSED
        },
        js = NoJsPlayer,
        loggedIn = { logged },
        awaitAudio = { awaitAudio(it) },
        clock = { now },
        timeoutMs = timeoutMs,
        aligner = aligner,
        songAudio = { songAudio(it) },
        metered = { metered },
    )

    private fun track(id: String = "song", video: Boolean = false) =
        Track(id, "Blinding Lights", listOf(ArtistRef(null, "The Weeknd")), durationMs = 200_000, isVideo = video)

    @Test fun videoTrackIsItsOwnClipWithoutNextRequest() = runTest {
        val r = resolver()
        val s = r.clip(track(video = true))!!
        assertEquals("song", s.clipVideoId)
        assertEquals("song", s.trackId)
        assertEquals(136, s.itag)
        assertEquals(720, s.height)
        assertTrue(s.requestHeaders.getValue("User-Agent").contains("Safari"))
        assertEquals(0, watches)
        assertEquals(minOf(4_000_000_000L, now + 21_540_000) - 300_000, s.expiresAtMs)
        r.clip(track(video = true))
        assertEquals(1, calls.size)
    }

    @Test fun officialPairKeepsSegments() = runTest {
        watch = {
            ClipJson.next(
                ClipJson.pair(
                    ClipJson.video("song", ClipTypes.ATV), ClipJson.video("clip", ClipTypes.OMV, "4:22"),
                    """{"segment":[${ClipJson.segment(0, 10_000, 200_000)}]}""",
                ),
            )
        }
        players = { _, _ -> ok(durationMs = 262_000) }
        val s = resolver().clip(track())!!
        assertEquals("clip", s.clipVideoId)
        assertEquals(listOf(ClipSegment(0, 10_000, 200_000)), s.segments)
        assertEquals(10_500L, s.clipPositionMs(500))
        assertNull(s.clipPositionMs(200_000))
        assertEquals(0, searches)
    }

    @Test fun searchResultIsExactOnlyIfPlayerConfirmsLength() = runTest {
        found = ClipJson.search(ClipJson.row("omv", "Blinding Lights", "The Weeknd", "3:20"))
        assertFalse(resolver().clip(track())!!.loose)
        players = { _, _ -> ok(durationMs = 210_000) }
        assertTrue(resolver().clip(track())!!.loose)
    }

    @Test fun longerOfficialClipIsShownLoosely() = runTest {
        found = ClipJson.search(ClipJson.row("omv", "Blinding Lights", "The Weeknd", "4:22"))
        players = { _, _ -> ok(durationMs = 262_000) }
        val r = resolver()
        val s = r.clip(track())!!
        assertEquals("omv", s.clipVideoId)
        assertTrue(s.loose)
        assertEquals(150_000L, s.clipPositionMs(150_000))
        assertEquals(1, searches)
        // после отказа ссылки клип остаётся неточным и не ищется заново
        r.invalidate("song")
        assertTrue(r.clip(track())!!.loose)
        assertEquals(1, searches)
    }

    @Test fun sameLengthWinsOverLoosePairAndOverOtherLengths() = runTest {
        watch = { ClipJson.next(ClipJson.pair(ClipJson.video("song", ClipTypes.ATV), ClipJson.video("pair", ClipTypes.OMV, "4:22"))) }
        found = ClipJson.search(
            ClipJson.row("long", "Blinding Lights", "The Weeknd", "4:22"), ClipJson.row("same", "Blinding Lights", "The Weeknd", "3:21"),
        )
        val s = resolver().clip(track())!!
        assertEquals("same", s.clipVideoId)
        assertFalse(s.loose)
    }

    @Test fun loosePairComesBeforeLooseSearch() = runTest {
        watch = { ClipJson.next(ClipJson.pair(ClipJson.video("song", ClipTypes.ATV), ClipJson.video("pair", ClipTypes.OMV, "4:30"))) }
        found = ClipJson.search(ClipJson.row("hit", "Blinding Lights", "The Weeknd", "4:22"))
        players = { _, _ -> ok(durationMs = 270_000) }
        val s = resolver().clip(track())!!
        assertEquals("pair", s.clipVideoId)
        assertTrue(s.loose)
    }

    @Test fun staticLooseCandidateGivesWayToTheNextOne() = runTest {
        found = ClipJson.search(
            ClipJson.row("art", "Blinding Lights", "The Weeknd", "3:30"), ClipJson.row("omv", "Blinding Lights", "The Weeknd", "4:22"),
        )
        players = { _, id -> if (id == "art") ok(video(bitrate = 60_000), durationMs = 210_000) else ok(durationMs = 262_000) }
        assertEquals("omv", resolver().clip(track())!!.clipVideoId)
    }

    @Test fun looseTeaserFoundByPlayerLengthIsDropped() = runTest {
        watch = { ClipJson.next(ClipJson.pair(ClipJson.video("song", ClipTypes.ATV), ClipJson.video("pair", ClipTypes.OMV, "4:30"))) }
        players = { _, _ -> ok(durationMs = 30_000) }
        assertNull(resolver().clip(track()))
    }

    @Test fun missingDurationIsTakenFromNext() = runTest {
        found = ClipJson.search(ClipJson.row("omv", "Blinding Lights", "The Weeknd", "3:20"))
        assertEquals("omv", resolver().clip(track().copy(durationMs = null))!!.clipVideoId)
    }

    @Test fun absenceIsCachedUntilLoginChangesOrExpires() = runTest {
        val r = resolver()
        assertNull(r.clip(track()))
        assertNull(r.clip(track()))
        assertEquals(1, watches)
        assertEquals(1, searches)
        assertTrue(calls.isEmpty())
        logged = true
        assertNull(r.clip(track()))
        assertEquals(2, watches)
        now += 7 * 3600_000L
        assertNull(r.clip(track()))
        assertEquals(3, watches)
    }

    @Test fun staticPictureIsNoClipAndOtherClientsAreNotAsked() = runTest {
        players = { _, _ -> ok(video(bitrate = 70_000)) }
        val r = resolver()
        assertNull(r.clip(track(video = true)))
        assertNull(r.clip(track(video = true)))
        assertEquals(1, calls.size)
    }

    @Test fun networkErrorsAreThrownAndNotCached() = runTest {
        watch = { throw IOException("нет сети") }
        val r = resolver()
        repeat(2) {
            try {
                r.clip(track())
                fail("ожидалась ошибка")
            } catch (_: IOException) {
            }
        }
        assertEquals(2, watches)
        players = { _, _ -> null }
        try {
            r.clip(track("v", video = true))
            fail("ожидалась ошибка")
        } catch (e: ClipUnavailableException) {
        }
        players = { _, _ -> ok() }
        assertNotNull(r.clip(track("v", video = true)))
    }

    @Test fun unplayableVideoIsSimplyNoClip() = runTest {
        players = { _, _ -> status("ERROR") }
        newPipe = NewPipeFetcher { NewPipeResult(emptyList(), null, "ua") }
        val r = resolver()
        assertNull(r.clip(track(video = true)))
        assertNull(r.clip(track(video = true)))
        assertEquals(2, calls.size)
    }

    @Test fun rejectedByRangeProbeFallsBackToNextClient() = runTest {
        probeOk = { !it.endsWith(":VISIONOS") }
        val s = resolver().clip(track(video = true))!!
        assertEquals(listOf("song:VISIONOS", "song:IOS_PRODUCER"), calls)
        assertEquals("song", s.clipVideoId)
    }

    @Test fun freshVisitorIsTriedWhenSessionIsLimited() = runTest {
        fresh = true
        probeOk = { it.endsWith(":fresh") }
        assertNotNull(resolver().clip(track(video = true)))
        assertEquals("song:fresh", calls.last())
    }

    private suspend fun failure(r: ClipResolverImpl, t: Track): ClipUnavailableException {
        try {
            r.clip(t)
        } catch (e: ClipUnavailableException) {
            return e
        }
        throw AssertionError("ожидалась ошибка")
    }

    @Test fun freshVisitorIsUsedOncePerTrackAndOnlyForRefusedTail() = runTest {
        fresh = true
        probeOk = { false }
        val r = resolver()
        failure(r, track(video = true))
        assertEquals(listOf("song:VISIONOS", "song:fresh", "song:IOS_PRODUCER", "np"), calls)
        calls.clear()
        failure(r, track(video = true))
        assertEquals(listOf("song:VISIONOS", "song:IOS_PRODUCER", "np"), calls)
        // другая ошибка (не 403 на хвосте) нового visitorData не заслуживает
        calls.clear()
        probeStatus = ProbeResult.FAILED
        failure(r, track("other", video = true))
        assertTrue(calls.none { it.endsWith(":fresh") })
    }

    @Test fun botCheckStopsTheChainAtOnce() = runTest {
        fresh = true
        logged = true
        players = { _, _ -> status("LOGIN_REQUIRED").copy(reason = "Войдите в аккаунт, чтобы подтвердить, что вы не бот") }
        failure(resolver(), track(video = true))
        assertEquals(listOf("song:VISIONOS"), calls)
    }

    @Test fun throttlingStopsTheChainAtOnce() = runTest {
        fresh = true
        playerHttp = 429
        failure(resolver(), track(video = true))
        assertEquals(listOf("song:VISIONOS"), calls)
        calls.clear()
        playerHttp = 200
        probeStatus = ProbeResult.THROTTLED
        failure(resolver(), track(video = true))
        assertEquals(listOf("song:VISIONOS"), calls)
        // на поиске пары и клипа тоже
        calls.clear()
        watch = { throw InnertubeHttpException(429, "") }
        val r = resolver()
        failure(r, track("a"))
        failure(r, track("b"))
        failure(r, track("c"))
        assertEquals(2, watches)
        assertTrue(calls.isEmpty())
    }

    @Test fun newPipeBotCheckCountsAsRefusal() = runTest {
        players = { _, _ -> status("UNPLAYABLE") }
        newPipe = NewPipeFetcher { calls += "np"; throw IOException("Sign in to confirm that you're not a bot") }
        val r = resolver()
        failure(r, track("a", video = true))
        failure(r, track("b", video = true))
        calls.clear()
        failure(r, track("c", video = true))
        assertTrue(calls.isEmpty())
    }

    @Test fun twoRefusalsInARowPauseSearchForHalfAnHour() = runTest {
        val r = resolver()
        assertNotNull(r.clip(track("cached", video = true)))
        var refuse = true
        players = { _, _ -> if (refuse) status("LOGIN_REQUIRED") else ok() }
        failure(r, track("a", video = true))
        failure(r, track("b", video = true))
        calls.clear()
        refuse = false
        now += ClipResolverImpl.PAUSE_MS - 1
        failure(r, track("c", video = true))
        failure(r, track("song"))
        assertTrue(calls.isEmpty())
        assertEquals(0, watches)
        // готовое из кэша отдаётся и во время паузы
        assertNotNull(r.clip(track("cached", video = true)))
        assertTrue(calls.isEmpty())
        now += 2
        refuse = true
        // после паузы первый же отказ включает её снова
        failure(r, track("c", video = true))
        calls.clear()
        refuse = false
        failure(r, track("d", video = true))
        assertTrue(calls.isEmpty())
        now += ClipResolverImpl.PAUSE_MS
        assertNotNull(r.clip(track("d", video = true)))
    }

    @Test fun successResetsTheRefusalCount() = runTest {
        var refuse = true
        players = { _, _ -> if (refuse) status("LOGIN_REQUIRED") else ok() }
        val r = resolver()
        failure(r, track("a", video = true))
        refuse = false
        assertNotNull(r.clip(track("b", video = true)))
        refuse = true
        failure(r, track("c", video = true))
        refuse = false
        assertNotNull(r.clip(track("d", video = true)))
    }

    @Test fun ageRestrictionIsSimplyNoClip() = runTest {
        logged = true
        val restricted = listOf(
            status("AGE_VERIFICATION_REQUIRED"),
            status("LOGIN_REQUIRED").copy(reason = "Sign in to confirm your age"),
            status("LOGIN_REQUIRED").copy(reason = "Anmelden", ageGate = true),
        )
        val r = resolver()
        restricted.forEachIndexed { i, p ->
            players = { _, _ -> p }
            assertNull(r.clip(track("v$i", video = true)))
            assertNull(r.clip(track("v$i", video = true)))
        }
        assertEquals(listOf("v0:VISIONOS", "v1:VISIONOS", "v2:VISIONOS"), calls)
    }

    @Test fun sabrOnlyAnswersDoNotWalkThroughEveryCandidate() = runTest {
        fresh = true
        found = ClipJson.search(
            ClipJson.row("same", "Blinding Lights", "The Weeknd", "3:20"), ClipJson.row("l1", "Blinding Lights", "The Weeknd", "3:30"),
            ClipJson.row("l2", "Blinding Lights", "The Weeknd", "4:00"), ClipJson.row("l3", "Blinding Lights", "The Weeknd", "4:22"),
        )
        // OK, но прямых видеодорожек нет ни у кого: это не отказ
        players = { _, _ -> ok(PlayerFormat(140, "audio/mp4", "https://g/140")) }
        newPipe = NewPipeFetcher { calls += "np"; NewPipeResult(emptyList(), null, "ua") }
        val r = resolver()
        val e = failure(r, track())
        assertTrue(e.message!!.contains("ссылка не получена"))
        assertEquals(ClipResolverImpl.MAX_PLAYER_CALLS, calls.size)
        assertEquals(0, probes)
        // не «клипа нет» и не отказ YouTube: следующее включение пробует снова, без паузы
        calls.clear()
        failure(r, track())
        assertEquals(ClipResolverImpl.MAX_PLAYER_CALLS, calls.size)
    }

    // ───── второй поиск без пометок в скобках ─────

    private fun remix(title: String = "ДУЛО (ROCK REMIX)") = Track("song", title, listOf(ArtistRef(null, "MORGENSHTERN")), durationMs = 125_000)

    @Test fun secondSearchWithoutBracketsFindsTheSameVersionOnly() = runTest {
        foundFor = { q ->
            if (q == "MORGENSHTERN ДУЛО") ClipJson.search(
                ClipJson.row("plain", "ДУЛО", "MORGENSHTERN", "2:05"), ClipJson.row("rock", "ДУЛО (ROCK REMIX)", "MORGENSHTERN", "2:10"),
            ) else ClipJson.search(ClipJson.row("other", "Cadillac", "MORGENSHTERN", "2:05"))
        }
        players = { _, _ -> ok(durationMs = 130_000) }
        val s = resolver().clip(remix())!!
        assertEquals("rock", s.clipVideoId)
        assertTrue(s.loose)
        assertEquals(listOf("MORGENSHTERN ДУЛО (ROCK REMIX)", "MORGENSHTERN ДУЛО"), queries)
    }

    @Test fun clipOfAnotherVersionIsNotTakenWithoutSoundCheck() = runTest {
        found = ClipJson.search(ClipJson.row("plain", "ДУЛО", "MORGENSHTERN", "2:05"))
        assertNull(resolver().clip(remix()))
        assertEquals(2, searches)
        found = ClipJson.search(ClipJson.row("rock", "ДУЛО (ROCK REMIX)", "MORGENSHTERN", "2:05"))
        assertNull(resolver().clip(remix("ДУЛО")))
        // без скобок второй запрос повторял бы первый
        assertEquals(3, searches)
    }

    private fun mislabelled() {
        found = ClipJson.search(ClipJson.row("rock", "ДУЛО (ROCK REMIX)", "MORGENSHTERN", "2:10"))
        players = { _, _ -> ok(video(), sound(249, 50_000), durationMs = 130_000) }
    }

    private fun match(score: Float, covered: Float = 1f) = ClipAlignment(listOf(ClipSegment(0, 5_000, 125_000)), score, covered)

    @Test fun otherVersionIsShownOnlyAfterAConfidentMatch() = runTest {
        mislabelled()
        aligning { match(0.9f) }
        val r = resolver()
        val plain = remix("ДУЛО")
        val s = r.clip(plain)!!
        assertEquals("rock", s.clipVideoId)
        assertTrue(s.needsCheck && s.loose)
        assertTrue(r.align(plain, s).shown().audioSync)
        assertFalse(r.clip(plain)!!.needsCheck)
        assertEquals(1, searches)
    }

    @Test fun otherVersionWithAWeakOrNoMatchIsHidden() = runTest {
        mislabelled()
        val plain = remix("ДУЛО")
        // общие слова на другой музыке дают схожесть около 0,6; кусок песни — тоже мало
        for (result in listOf(match(0.6f), match(0.9f, 0.6f), null)) {
            aligning { result }
            val r = resolver()
            assertEquals(ClipCheck.Hide("другой звук"), r.align(plain, r.clip(plain)!!))
            assertTrue(r.clip(plain)!!.needsCheck)
        }
        aligning { throw IOException("обрыв") }
        val r = resolver()
        assertEquals(ClipCheck.Hide("сравнить не удалось"), r.align(plain, r.clip(plain)!!))
    }

    private fun bothVersions() {
        found = ClipJson.search(
            ClipJson.row("rock", "ДУЛО (ROCK REMIX)", "MORGENSHTERN", "2:05"), ClipJson.row("own", "ДУЛО", "MORGENSHTERN", "2:40"),
        )
        players = { _, id -> ok(video(), sound(249, 50_000).copy(url = "https://g/$id"), durationMs = if (id == "own") 160_000 else 130_000) }
    }

    @Test fun matchingOtherVersionBeatsTheClipWithAnotherSound() = runTest {
        bothVersions()
        aligner = ClipAligner { _, clip -> aligned += "" to clip.url; match(0.9f).takeIf { clip.url == "https://g/rock" } }
        val r = resolver()
        val plain = remix("ДУЛО")
        val s = r.clip(plain)!!
        assertEquals("own", s.clipVideoId)
        assertTrue(s.needsCheck)
        val shown = r.align(plain, s).shown()
        assertEquals("rock", shown.clipVideoId)
        assertTrue(shown.audioSync)
        assertEquals(shown, r.clip(plain))
        assertEquals(listOf("https://g/own", "https://g/rock"), aligned.map { it.second })
    }

    @Test fun ownClipStaysWhenTheOtherVersionDoesNotMatchEither() = runTest {
        bothVersions()
        aligning { null }
        val r = resolver()
        val plain = remix("ДУЛО")
        val first = r.align(plain, r.clip(plain)!!)
        assertEquals("own", first.shown().clipVideoId)
        assertEquals("другой звук", (first as ClipCheck.Show).note)
        calls.clear()
        assertEquals("own", r.align(plain, r.clip(plain)!!).shown().clipVideoId)
        assertTrue(calls.isEmpty())
        assertEquals(2, aligned.size)
    }

    @Test fun noSecondSearchWhenTheFullNameWasEnough() = runTest {
        found = ClipJson.search(ClipJson.row("rock", "ДУЛО (ROCK REMIX)", "MORGENSHTERN", "2:10"))
        players = { _, _ -> ok(durationMs = 130_000) }
        assertEquals("rock", resolver().clip(remix())!!.clipVideoId)
        assertEquals(1, searches)
    }

    // ───── сравнение звука ─────

    private fun sound(itag: Int, bitrate: Int, mime: String = "audio/webm; codecs=\"opus\"") =
        PlayerFormat(itag, mime, "https://g/$itag?expire=4000000", averageBitrate = bitrate, contentLength = 800_000)

    private fun looseClip() {
        found = ClipJson.search(ClipJson.row("omv", "Blinding Lights", "The Weeknd", "4:22"))
        players = { _, _ -> ok(video(), sound(251, 130_000), sound(139, 48_000, "audio/mp4"), sound(249, 50_000), durationMs = 262_000) }
    }

    private fun found(lagMs: Long) = ClipAlignment(listOf(ClipSegment(0, lagMs, 200_000)), 0.9f)

    private fun aligning(result: () -> ClipAlignment?) {
        aligner = ClipAligner { song, clip -> aligned += song.url to clip.url; result() }
    }

    /** Песня [id] играет вместо известного клипа «omv» длиной [clipMs]. */
    private fun replaced(id: String, clipMs: Long): Track {
        ReplacedClips.note(id, "omv")
        players = { _, _ -> ok(video(), sound(249, 50_000), durationMs = clipMs) }
        return track(id)
    }

    @Test fun replacedClipIsTakenWithoutNextAndSearchAndShiftedBySound() = runTest {
        val song = replaced("replaced-shift", 200_000)
        aligning { found(8_000) }
        val r = resolver()
        val s = r.clip(song)!!
        assertEquals("omv", s.clipVideoId)
        assertEquals(8_000L, r.align(song, s).shown().clipPositionMs(0))
        assertEquals(0, watches)
        assertEquals(0, searches)
    }

    @Test fun replacedClipOfTheSameLengthButAnotherRecordingGoesAsAPairWithoutAMap() = runTest {
        val song = replaced("replaced-other", 201_000)
        aligning { null }
        val r = resolver()
        val shown = r.align(song, r.clip(song)!!).shown()
        assertFalse(shown.loose || shown.needsCheck || shown.audioSync)
        assertEquals(60_000L, shown.clipPositionMs(60_000))
        assertNull("после конца клипа по кругу не идёт", shown.clipPositionMs(201_000))
        assertEquals("из памяти — так же", shown, r.clip(song))
    }

    @Test fun replacedClipOfAnotherLengthStaysABackground() = runTest {
        val song = replaced("replaced-long", 262_000)
        aligning { null }
        val r = resolver()
        assertTrue(r.align(song, r.clip(song)!!).shown().loose)
    }

    @Test fun onMeteredNetworkSoundIsNotCompared() = runTest {
        looseClip()
        aligning { found(8_000) }
        metered = true
        val r = resolver()
        val s = r.clip(track())!!
        assertTrue(r.align(track(), s).shown().loose)
        assertTrue(aligned.isEmpty())
        // по Wi-Fi сверяется: отказ на лимитной сети не запоминается
        metered = false
        assertTrue(r.align(track(), s).shown().audioSync)
        assertEquals(1, aligned.size)
    }

    @Test fun looseClipIsAlignedByItsLightestOpusAndRemembered() = runTest {
        looseClip()
        aligning { found(8_000) }
        val r = resolver()
        val s = r.clip(track())!!
        assertTrue(s.loose)
        val timed = r.align(track(), s).shown()
        assertFalse(timed.loose)
        assertTrue(timed.audioSync)
        assertEquals(68_000L, timed.clipPositionMs(60_000))
        assertEquals(listOf("https://g/song" to "https://g/249?expire=4000000"), aligned)
        // звук клипа — из того же ответа плеера
        assertEquals(1, calls.size)
        // дальше клип сразу с картой времени, в том числе после обновления ссылки
        assertEquals(timed, r.clip(track()))
        r.invalidate("song")
        val again = r.clip(track())!!
        assertTrue(again.audioSync)
        assertEquals(ClipCheck.Show(again), r.align(track(), again))
        assertEquals(1, aligned.size)
    }

    @Test fun anotherSoundIsShownAsItWasAndIsNotComparedAgain() = runTest {
        looseClip()
        aligning { null }
        val r = resolver()
        val s = r.clip(track())!!
        assertFalse(s.needsCheck)
        repeat(2) { assertEquals(ClipCheck.Show(s, "другой звук"), r.align(track(), s)) }
        assertEquals(1, aligned.size)
        assertTrue(r.clip(track())!!.loose)
    }

    @Test fun failedComparisonIsNotAnotherSound() = runTest {
        looseClip()
        aligning { throw IOException("обрыв") }
        val r = resolver()
        val s = r.clip(track())!!
        // клип остаётся как есть; качаем не больше двух раз
        repeat(4) { assertEquals(ClipCheck.Show(s, "сравнить не удалось"), r.align(track(), s)) }
        assertEquals(2, aligned.size)
        assertTrue(r.clip(track())!!.loose)
    }

    @Test fun throttledSoundDownloadCountsAsRefusal() = runTest {
        looseClip()
        aligning { throw HttpStatusException(429) }
        val r = resolver()
        val s = r.clip(track())!!
        r.align(track(), s)
        r.align(track(), s)
        // два отказа подряд — поиск клипов молчит
        try {
            r.clip(track("other", video = true))
            fail("ожидалась пауза")
        } catch (_: ClipUnavailableException) {
        }
    }

    @Test fun songWithoutAReadyLinkCostsOnePlayerRequest() = runTest {
        looseClip()
        aligning { found(1_000) }
        songAudio = { null }
        val r = resolver()
        val s = r.clip(track())!!
        calls.clear()
        assertTrue(r.align(track(), s).shown().audioSync)
        assertEquals(listOf("song:VISIONOS"), calls)
        assertEquals("https://g/249?expire=4000000", aligned.single().first)
    }

    @Test fun exactClipIsNotCompared() = runTest {
        aligning { found(1_000) }
        val r = resolver()
        val s = r.clip(track(video = true))!!
        assertEquals(ClipCheck.Show(s), r.align(track(video = true), s))
        assertTrue(aligned.isEmpty())
    }

    @Test fun cancelledComparisonStartsAgainLater() = runTest {
        looseClip()
        var hang = true
        aligner = ClipAligner { song, clip ->
            aligned += song.url to clip.url
            if (hang) awaitCancellation()
            found(2_000)
        }
        val r = resolver()
        val s = r.clip(track())!!
        repeat(3) {
            val job = launch { r.align(track(), s) }
            runCurrent()
            job.cancelAndJoin()
        }
        hang = false
        assertTrue(r.align(track(), s).shown().audioSync)
        assertEquals(4, aligned.size)
    }

    @Test fun lightestSoundPrefersOpusAndTheOriginalTrack() {
        val dub = sound(249, 40_000).copy(isDefaultTrack = false)
        val drc = sound(249, 45_000).copy(isDrc = true)
        assertEquals(250, ClipFormats.pickSound(listOf(video(), dub, drc, sound(139, 48_000, "audio/mp4"), sound(250, 70_000)))!!.itag)
        assertEquals(139, ClipFormats.pickSound(listOf(sound(140, 128_000, "audio/mp4"), sound(139, 48_000, "audio/mp4")))!!.itag)
        assertNull(ClipFormats.pickSound(listOf(video())))
    }

    @Test fun ordinaryTrackCostsFewRequests() = runTest {
        resolver().clip(track("video", video = true))
        assertEquals(listOf("video:VISIONOS"), calls)
        assertEquals(1, probes)
        calls.clear()
        probes = 0
        found = ClipJson.search(ClipJson.row("omv", "Blinding Lights", "The Weeknd", "3:20"))
        resolver().clip(track())
        assertEquals(listOf("omv:VISIONOS"), calls)
        assertEquals(listOf(1, 1, 1), listOf(watches, searches, probes))
    }

    @Test fun rangeProbeAsksOnlyForTheTail() = runTest {
        val ranges = mutableListOf<String?>()
        var code = 206
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            ranges += chain.request().header("Range")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("x")
                .body((if (code == 206) "data" else "").toResponseBody()).build()
        }.build()
        val probe = RangeClipProbe(RangeProbe(http))
        val expected = mapOf(206 to ProbeResult.OK, 403 to ProbeResult.TAIL_REFUSED, 429 to ProbeResult.THROTTLED, 500 to ProbeResult.FAILED)
        for ((status, result) in expected) {
            code = status
            assertEquals(result, probe.check("https://g/v", emptyMap(), 5_000_000))
        }
        assertEquals(List(4) { "bytes=4998976-4999999" }, ranges)
    }

    @Test fun invalidateGivesNewLinkFromAnotherClientWithoutSearchingAgain() = runTest {
        found = ClipJson.search(ClipJson.row("omv", "Blinding Lights", "The Weeknd", "3:20"))
        val r = resolver()
        r.clip(track())
        r.invalidate("song")
        assertEquals("omv", r.clip(track())!!.clipVideoId)
        assertEquals(listOf("omv:VISIONOS", "omv:IOS_PRODUCER"), calls)
        assertEquals(1, searches)
        assertEquals(1, watches)
        // истёкшая ссылка берётся заново сама и клиента не штрафует
        now += 7 * 3600_000L
        r.clip(track())
        assertEquals(3, calls.size)
    }

    @Test fun waitsForAudioBeforeAskingAnything() = runTest {
        val audio = CompletableDeferred<Unit>()
        awaitAudio = { audio.await() }
        val r = resolver()
        val result = async { r.clip(track(video = true)) }
        runCurrent()
        assertTrue(calls.isEmpty())
        audio.complete(Unit)
        assertNotNull(result.await())
    }

    @Test fun cancellationIsNotCachedAndReleasesTheTrack() = runTest {
        players = { _, _ -> awaitCancellation() }
        val r = resolver()
        val job = launch { r.clip(track(video = true)) }
        runCurrent()
        job.cancelAndJoin()
        players = { _, _ -> ok() }
        assertNotNull(r.clip(track(video = true)))
    }

    @Test fun timeoutIsAnErrorNotACancellation() = runTest {
        players = { _, _ -> delay(60_000); ok() }
        val r = resolver(timeoutMs = 5_000)
        try {
            r.clip(track(video = true))
            fail("ожидалась ошибка")
        } catch (_: ClipUnavailableException) {
        }
    }
}
