package com.volna.music.data.stream

import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.StreamUnavailableException
import com.volna.music.domain.model.Account
import com.volna.music.domain.model.AudioQuality
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StreamResolverImplTest {
    private class FakeAuth(logged: Boolean = false) : AuthRepository {
        override val state: StateFlow<AuthState> = MutableStateFlow(if (logged) AuthState.LoggedIn(Account("x")) else AuthState.Guest)
        override suspend fun completeLogin(cookies: String) {}
        override suspend fun logout() {}
        override suspend fun availableAccounts() = emptyList<Account>()
        override suspend fun selectAccount(account: Account) {}
        override suspend fun authHeaders(origin: String) = mapOf("Origin" to origin)
        override suspend fun visitorData() = "vd"
    }

    private fun parsed(vararg itags: Int, status: String = "OK") = ParsedPlayer(
        status, null,
        itags.map { PlayerFormat(it, "audio/mp4", "https://g/$it?expire=${4_000_000_000L}", bitrate = 128_000, averageBitrate = 128_000, contentLength = 1_000_000) },
        21540, 200_000, null, null, null, true, false, "t",
    )

    private val noHealth = object : ClientHealth.Persistence { override fun load(): String? = null; override fun save(text: String) {} }
    private var now = 1_000_000L

    /** [responses]: ключ — "<videoId>:<клиент>" или просто "<клиент>" для любого видео. */
    private fun resolver(
        responses: Map<String, ParsedPlayer?>,
        rangeFail: Set<String> = emptySet(),
        logged: Boolean = false,
        calls: MutableList<String> = mutableListOf(),
        np: NewPipeFetcher = NewPipeFetcher { throw IllegalStateException("np off") },
        health: ClientHealth = ClientHealth(noHealth) { now },
        alt: AlternativeFinder = NoAlternativeFinder,
        scope: CoroutineScope? = null,
        rangeCalls: MutableList<String> = mutableListOf(),
        js: JsPlayer = object : JsPlayer {
            override suspend fun signatureTimestamp(videoId: String) = 1
            override suspend fun materialize(videoId: String, f: PlayerFormat) = f.url
        },
    ) = StreamResolverImpl(
        player = { v, id ->
            calls += v.key
            val p = responses["$id:${v.key}"] ?: responses[v.key]
            PlayerCallResult(200, p, if (p == null) "HTTP 403" else null)
        },
        ranges = { url, h, _, second -> rangeCalls += url; RangeCheck(!rangeFail.any { url.contains(it) || h["User-Agent"]!!.contains(it) }, "r second=$second") },
        newPipe = np, auth = FakeAuth(logged), health = health, js = js, alternatives = alt, scope = scope, clock = { now },
    )

    @Test fun mainStageFirstAndCached() = runTest {
        val calls = mutableListOf<String>()
        val r = resolver(mapOf("VISIONOS" to parsed(140, 251)), calls = calls)
        val s = r.resolve("vid", AudioQuality.HIGH)
        assertEquals("VISIONOS", s.client)
        assertEquals(251, s.itag)
        assertEquals(listOf("VISIONOS"), calls)
        r.resolve("vid", AudioQuality.HIGH)
        assertEquals(1, calls.size)
        assertTrue(s.expiresAtMs <= 1_000_000L + 21540 * 1000 - 300_000)
    }

    @Test fun mainOrderIsVisionosProducerNewPipeThenTail() = runTest {
        val calls = mutableListOf<String>()
        val r = resolver(emptyMap(), calls = calls)
        try { r.resolve("v", AudioQuality.HIGH); fail() } catch (e: StreamUnavailableException) {
            assertEquals(listOf("VISIONOS", "IOS_PRODUCER", "NEWPIPE", "TV_SAMSUNG", "ANDROID_VR", "TVHTML5", "IOS"), e.attempts.map { it.client })
        }
    }

    @Test fun fallsThroughStatusAndRangeFailures() = runTest {
        val r = resolver(
            mapOf("VISIONOS" to parsed(status = "LOGIN_REQUIRED"), "IOS_PRODUCER" to parsed(140)),
            rangeFail = setOf("ytcreator"),
        )
        // IOS_PRODUCER падает по Range, NewPipe выключен → хвост: ANDROID_VR
        val r2 = resolver(mapOf("VISIONOS" to parsed(status = "ERROR"), "ANDROID_VR" to parsed(140)))
        assertEquals("ANDROID_VR", r2.resolve("v", AudioQuality.NORMAL).client)
        try { r.resolve("v", AudioQuality.NORMAL); fail() } catch (e: StreamUnavailableException) {
            assertEquals(false, e.attempts.first { it.client == "IOS_PRODUCER" }.rangeCheckOk)
        }
    }

    @Test fun usesNewPipeInMainStage() = runTest {
        val np = NewPipeFetcher { NewPipeResult(listOf(PlayerFormat(140, "audio/mp4", "https://np/140", bitrate = 128000)), 1000, "ua") }
        val calls = mutableListOf<String>()
        val s = resolver(emptyMap(), np = np, calls = calls).resolve("v", AudioQuality.HIGH)
        assertEquals("NEWPIPE", s.client)
        assertEquals(listOf("VISIONOS", "IOS_PRODUCER"), calls) // хвост не трогаем
    }

    @Test fun authClientsOnlyOnLoginRequired() = runTest {
        val calls = mutableListOf<String>()
        // залогинен, но трек играет без входа → авторизованные клиенты не вызываются
        resolver(mapOf("VISIONOS" to parsed(140)), logged = true, calls = calls).resolve("v", AudioQuality.HIGH)
        assertEquals(listOf("VISIONOS"), calls)
        // возрастное ограничение → после основной ступени пробуем auth, до хвоста
        calls.clear()
        val r = resolver(
            mapOf("VISIONOS" to parsed(status = "LOGIN_REQUIRED"), "VISIONOS+auth" to parsed(140)),
            logged = true, calls = calls,
        )
        val s = r.resolve("v", AudioQuality.HIGH)
        assertEquals("VISIONOS+auth", s.client)
        assertEquals(listOf("VISIONOS", "IOS_PRODUCER", "TV_SAMSUNG+auth", "VISIONOS+auth"), calls.filter { it != "NEWPIPE" })
    }

    @Test fun guestNeverUsesAuthClients() = runTest {
        val calls = mutableListOf<String>()
        try { resolver(mapOf("VISIONOS" to parsed(status = "LOGIN_REQUIRED")), calls = calls).resolve("v", AudioQuality.HIGH); fail() } catch (_: StreamUnavailableException) {}
        assertFalse(calls.any { it.endsWith("+auth") })
    }

    @Test fun maxQualityLoggedInTriesAuthFirst() = runTest {
        val calls = mutableListOf<String>()
        val r = resolver(mapOf("TV_SAMSUNG+auth" to parsed(774, 251)), logged = true, calls = calls)
        val s = r.resolve("v", AudioQuality.MAX)
        assertEquals("TV_SAMSUNG+auth", s.client)
        assertEquals(774, s.itag)
        assertEquals(listOf("TV_SAMSUNG+auth"), calls)
    }

    @Test fun nChallengeUrlsNeedJs() = runTest {
        val p = ParsedPlayer("OK", null, listOf(PlayerFormat(140, "audio/mp4", "https://g/v?a=1&n=abc")), null, null, null, null, null, false, false, null)
        try { resolver(mapOf("VISIONOS" to p), js = NoJsPlayer).resolve("v", AudioQuality.HIGH); fail() } catch (e: StreamUnavailableException) {
            assertTrue(e.attempts.first { it.client == "VISIONOS" }.error!!.contains("расшифровать"))
        }
    }

    @Test fun cipherFormatsAreMaterializedViaJs() = runTest {
        val p = ParsedPlayer("OK", null, listOf(PlayerFormat(251, "audio/webm", null, hasCipher = true, cipher = "s=a&sp=sig&url=x", bitrate = 128000)), null, null, null, null, null, false, false, null)
        val js = object : JsPlayer {
            override suspend fun signatureTimestamp(videoId: String) = 7
            override suspend fun materialize(videoId: String, f: PlayerFormat) = "https://decoded/${f.itag}"
        }
        val s = resolver(mapOf("VISIONOS" to p), js = js).resolve("v", AudioQuality.HIGH)
        assertEquals("https://decoded/251", s.url)
    }

    @Test fun healthReordersChainAndInvalidateDemotesClient() = runTest {
        val health = ClientHealth(noHealth) { now }
        val calls = mutableListOf<String>()
        val r = resolver(mapOf("VISIONOS" to parsed(140), "IOS_PRODUCER" to parsed(140)), calls = calls, health = health)
        r.resolve("a", AudioQuality.HIGH)
        r.invalidate("a")
        r.invalidate("b")
        health.recordLateFailure("VISIONOS")
        calls.clear()
        assertEquals("IOS_PRODUCER", r.resolve("d", AudioQuality.HIGH).client)
        assertEquals("IOS_PRODUCER", calls.first())
        calls.clear()
        r.resolve("a", AudioQuality.HIGH)
        assertEquals("IOS_PRODUCER", calls.first())
    }

    @Test fun trustedClientSkipsRangeAndVerifiesInBackground() = runTest {
        val health = ClientHealth(noHealth) { now }
        repeat(6) { health.record("VISIONOS", true) }
        val rangeCalls = mutableListOf<String>()
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val r = resolver(mapOf("VISIONOS" to parsed(140)), health = health, scope = scope, rangeCalls = rangeCalls)
        val s = r.resolve("v", AudioQuality.HIGH)
        assertEquals("VISIONOS", s.client)
        assertEquals(1, rangeCalls.size) // только фоновая проверка (Unconfined — уже выполнена)
        // фоновая проверка провалилась → кэш отозван, клиент понижен
        val r2 = resolver(mapOf("VISIONOS" to parsed(140), "IOS_PRODUCER" to parsed(140)), rangeFail = setOf("g/"), health = health, scope = scope)
        r2.resolve("w", AudioQuality.HIGH)
        assertFalse(health.snapshot().getValue("VISIONOS").trusted())
    }

    @Test fun untrustedClientIsVerifiedInline() = runTest {
        val rangeCalls = mutableListOf<String>()
        resolver(mapOf("VISIONOS" to parsed(140)), rangeCalls = rangeCalls).resolve("v", AudioQuality.HIGH)
        assertEquals(1, rangeCalls.size)
    }

    @Test fun prefetchWarmsCacheAndSwallowsErrors() = runTest {
        val calls = mutableListOf<String>()
        val r = resolver(mapOf("VISIONOS" to parsed(140)), calls = calls)
        r.prefetch("next", AudioQuality.HIGH)
        val n = calls.size
        r.resolve("next", AudioQuality.HIGH)
        assertEquals(n, calls.size)
        resolver(emptyMap()).prefetch("none", AudioQuality.HIGH) // не бросает
    }

    @Test fun regionBlockedTrackUsesAlternativeAndRemembersIt() = runTest {
        val calls = mutableListOf<String>()
        val finds = mutableListOf<String>()
        val saved = mutableMapOf<String, String>()
        val store = object : AlternativeStore {
            override fun load() = saved.toMap()
            override fun save(map: Map<String, String>) { saved.clear(); saved.putAll(map) }
        }
        val responses = mapOf("blocked:VISIONOS" to parsed(status = "UNPLAYABLE"), "alt1:VISIONOS" to parsed(140))
        val finder = AlternativeFinder { finds += it; "alt1" }
        val r = StreamResolverImpl(
            { v, id -> calls += "$id:${v.key}"; responses["$id:${v.key}"].let { PlayerCallResult(200, it, if (it == null) "HTTP 403" else null) } },
            { _, _, _, _ -> RangeCheck(true, "") }, { throw IllegalStateException() }, FakeAuth(), ClientHealth(noHealth) { now },
            alternatives = finder, altStore = store, clock = { now },
        )
        val s = r.resolve("blocked", AudioQuality.HIGH)
        assertEquals("blocked", s.videoId) // для потребителя id прежний
        assertEquals("alt1", r.alternativeOf("blocked"))
        assertEquals(mapOf("blocked" to "alt1"), saved)
        // следующий раз (после invalidate) сразу идём на альтернативу, без поиска
        r.invalidate("blocked"); calls.clear()
        r.resolve("blocked", AudioQuality.HIGH)
        assertEquals(1, finds.size)
        assertEquals("alt1:VISIONOS", calls.first())
        // и после перезапуска приложения
        val r2 = StreamResolverImpl({ _, _ -> PlayerCallResult(200, null, "x") }, { _, _, _, _ -> RangeCheck(true, "") }, { throw IllegalStateException() }, FakeAuth(), ClientHealth(noHealth) { now }, altStore = store)
        assertEquals("alt1", r2.alternativeOf("blocked"))
    }

    @Test fun noAlternativeKeepsOriginalError() = runTest {
        try { resolver(emptyMap(), alt = { null }).resolve("v", AudioQuality.HIGH); fail() } catch (e: StreamUnavailableException) {
            assertFalse(e.attempts.any { it.client.startsWith("alt:") })
        }
        assertNull(resolver(emptyMap()).alternativeOf("v"))
    }

    @Test fun diagnoseRunsEveryClientWithSecondRange() = runTest {
        val r = resolver(mapOf("VISIONOS" to parsed(139, 140, 251), "ANDROID_VR" to parsed(140)), rangeFail = setOf("vr.oculus"))
        val d = r.diagnose("v")
        assertEquals(7, d.size)
        assertTrue(d.first { it.client == "VISIONOS" }.ok)
        assertEquals(listOf(139, 140, 251), d.first { it.client == "VISIONOS" }.itags)
        assertEquals(true, d.first { it.client == "VISIONOS" }.rangeCheckOk)
        assertEquals(false, d.first { it.client == "ANDROID_VR" }.rangeCheckOk)
    }

    private fun directResolver(
        player: PlayerFetcher, finder: AlternativeFinder = NoAlternativeFinder, store: AlternativeStore? = null,
        health: ClientHealth = ClientHealth(noHealth) { now }, timeout: Long = 20_000L,
    ) = StreamResolverImpl(
        player, { _, _, _, _ -> RangeCheck(true, "") }, { throw IllegalStateException() }, FakeAuth(), health,
        alternatives = finder, altStore = store, clock = { now }, resolveTimeoutMs = timeout,
    )

    /** Подбор адреса ждёт свежие cookie (Windows) не дольше пары секунд: потолок задан для всех запросов внутри. */
    @Test fun resolveLimitsWaitingForCookies() = runTest {
        var left: Long? = null
        val r = directResolver({ _, _ ->
            left = kotlin.coroutines.coroutineContext[com.volna.music.data.auth.CookieWaitLimit]?.leftMs
            PlayerCallResult(200, null, "x")
        })
        try { r.resolve("v", AudioQuality.HIGH); fail() } catch (e: StreamUnavailableException) { }
        assertTrue("$left", left != null && left!! in 1..StreamResolverImpl.COOKIE_WAIT_MS)
        assertTrue(StreamResolverImpl.COOKIE_WAIT_MS <= 3_000)
    }

    @Test fun resolveTimesOutWithUnavailableInsteadOfCancellation() = runTest {
        val r = directResolver({ _, _ -> kotlinx.coroutines.delay(Long.MAX_VALUE); PlayerCallResult(200, null, "x") }, timeout = 5_000)
        try { r.resolve("v", AudioQuality.HIGH); fail() } catch (e: StreamUnavailableException) {
            assertTrue(e.attempts.single().error!!.contains("Таймаут"))
        }
    }

    @Test fun alternativeExpiresAfterTtlAndOriginalIsTriedFirst() = runTest {
        val calls = mutableListOf<String>()
        val responses = mutableMapOf("blocked:VISIONOS" to parsed(status = "UNPLAYABLE"), "alt1:VISIONOS" to parsed(140))
        val r = directResolver({ v, id -> calls += "$id:${v.key}"; PlayerCallResult(200, responses["$id:${v.key}"], null) }, { "alt1" })
        r.resolve("blocked", AudioQuality.HIGH)
        assertEquals("alt1", r.alternativeOf("blocked"))
        // оригинал разблокирован, но альтернатива ещё свежа → идём сразу на неё
        r.invalidate("blocked"); calls.clear()
        r.resolve("blocked", AudioQuality.HIGH)
        assertEquals("alt1:VISIONOS", calls.first())
        // прошло > 7 дней: запись протухла, первым пробуется оригинал
        responses["blocked:VISIONOS"] = parsed(251)
        now += 8L * 24 * 3600_000
        assertNull(r.alternativeOf("blocked"))
        r.invalidate("blocked"); calls.clear()
        assertEquals(251, r.resolve("blocked", AudioQuality.HIGH).itag)
        assertEquals("blocked:VISIONOS", calls.first())
    }

    @Test fun invalidateOfExpiredLinkDoesNotPenalizeClient() = runTest {
        val health = ClientHealth(noHealth) { now }
        val calls = mutableListOf<String>()
        val r = directResolver({ v, id -> calls += "$id:${v.key}"; PlayerCallResult(200, parsed(140), null) }, health = health)
        r.resolve("a", AudioQuality.HIGH)
        now += 10_000_000_000L // ссылка давно истекла
        r.invalidate("a")
        calls.clear()
        assertEquals("VISIONOS", r.resolve("a", AudioQuality.HIGH).client)
        assertEquals("a:VISIONOS", calls.first())
    }
}
