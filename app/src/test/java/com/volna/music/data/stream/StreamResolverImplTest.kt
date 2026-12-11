package com.volna.music.data.stream

import com.volna.music.data.auth.WebRemix
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.StreamUnavailableException
import com.volna.music.domain.model.Account
import com.volna.music.domain.model.AudioQuality
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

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

    private fun resolver(
        responses: Map<String, ParsedPlayer?>,
        rangeFail: Set<String> = emptySet(),
        logged: Boolean = false,
        calls: MutableList<String> = mutableListOf(),
        np: NewPipeFetcher = NewPipeFetcher { throw IllegalStateException("np off") },
        health: ClientHealth = ClientHealth(noHealth) { now },
    ) = StreamResolverImpl(
        player = { v, _ -> calls += v.key; PlayerCallResult(200, responses[v.key], if (responses[v.key] == null) "HTTP 403" else null) },
        ranges = { url, h, _, second -> RangeCheck(!rangeFail.any { url.contains(it) || h["User-Agent"]!!.contains(it) }, "r second=$second") },
        newPipe = np, auth = FakeAuth(logged), health = health, clock = { now },
    )

    @Test fun firstWorkingClientWinsAndIsCached() = runTest {
        val calls = mutableListOf<String>()
        val r = resolver(mapOf("VISIONOS" to parsed(140, 251)), calls = calls)
        val s = r.resolve("vid", AudioQuality.HIGH)
        assertEquals("VISIONOS", s.client)
        assertEquals(251, s.itag)
        assertEquals(listOf("VISIONOS"), calls)
        r.resolve("vid", AudioQuality.HIGH)
        assertEquals(1, calls.size) // кэш
        // срок: expire=4e9 → минус запас 5 минут
        assertTrue(s.expiresAtMs <= 1_000_000L + 21540 * 1000 - 300_000)
    }

    @Test fun fallsThroughStatusAndRangeFailures() = runTest {
        val r = resolver(
            mapOf("VISIONOS" to parsed(status = "LOGIN_REQUIRED"), "TVHTML5" to parsed(140), "TV_SAMSUNG" to null, "ANDROID_VR" to parsed(140), "IOS_PRODUCER" to parsed(140)),
            rangeFail = setOf("ANDROID_VR", "ytcreator"),
        )
        // TVHTML5 тоже падает по Range (ищем по UA клиента)
        val r2 = resolver(
            mapOf("VISIONOS" to parsed(status = "LOGIN_REQUIRED"), "ANDROID_VR" to parsed(140), "IOS_PRODUCER" to parsed(140)),
            rangeFail = setOf("vr.oculus"),
        )
        assertEquals("IOS_PRODUCER", r2.resolve("v", AudioQuality.NORMAL).client)
        assertEquals("TVHTML5", r.resolve("v", AudioQuality.NORMAL).client)
    }

    @Test fun usesNewPipeLastAndReportsAllAttempts() = runTest {
        val np = NewPipeFetcher { NewPipeResult(listOf(PlayerFormat(140, "audio/mp4", "https://np/140", bitrate = 128000)), 1000, "ua") }
        val r = resolver(emptyMap(), np = np)
        val s = r.resolve("v", AudioQuality.HIGH)
        assertEquals("NEWPIPE", s.client)
        val r2 = resolver(emptyMap())
        try { r2.resolve("v", AudioQuality.HIGH); fail() } catch (e: StreamUnavailableException) {
            assertEquals(7, e.attempts.size) // 6 клиентов гостя + NewPipe
            assertFalse(e.attempts.any { it.ok })
            assertEquals("NEWPIPE", e.attempts.last().client)
        }
    }

    @Test fun loggedInStartsWithAuthVariants() = runTest {
        val calls = mutableListOf<String>()
        resolver(mapOf("WEB_REMIX+auth" to parsed(774, 251)), logged = true, calls = calls).also {
            val s = it.resolve("v", AudioQuality.MAX)
            assertEquals("WEB_REMIX+auth", s.client)
            assertEquals(774, s.itag)
        }
        assertEquals(listOf("WEB_REMIX+auth"), calls)
    }

    @Test fun nChallengeUrlsAreRejected() = runTest {
        val p = ParsedPlayer("OK", null, listOf(PlayerFormat(140, "audio/mp4", "https://g/v?a=1&n=abc")), null, null, null, null, null, false, false, null)
        val r = resolver(mapOf("VISIONOS" to p))
        try { r.resolve("v", AudioQuality.HIGH); fail() } catch (e: StreamUnavailableException) {
            assertTrue(e.attempts.first { it.client == "VISIONOS" }.error!!.contains("нет прямых"))
        }
    }

    @Test fun healthReordersChainAndInvalidateDemotesClient() = runTest {
        val health = ClientHealth(noHealth) { now }
        val calls = mutableListOf<String>()
        val r = resolver(mapOf("VISIONOS" to parsed(140), "TVHTML5" to parsed(140)), calls = calls, health = health)
        r.resolve("a", AudioQuality.HIGH)
        // VISIONOS отдал 403 при воспроизведении → успех отозван, клиент уходит вниз
        r.invalidate("a")
        calls.clear()
        val s = r.resolve("d", AudioQuality.HIGH)
        assertEquals("TVHTML5", s.client)
        assertEquals("TVHTML5", calls.first())
        // для самого видео «плохой» клиент не первый
        calls.clear()
        r.resolve("a", AudioQuality.HIGH)
        assertEquals("TVHTML5", calls.first())
    }

    @Test fun diagnoseRunsEveryClientWithSecondRange() = runTest {
        val r = resolver(mapOf("VISIONOS" to parsed(139, 140, 251), "ANDROID_VR" to parsed(140)), rangeFail = setOf("vr.oculus"))
        val d = r.diagnose("v")
        assertEquals(7, d.size)
        assertTrue(d.first { it.client == "VISIONOS" }.ok)
        assertEquals(listOf(139, 140, 251), d.first { it.client == "VISIONOS" }.itags)
        assertEquals(true, d.first { it.client == "VISIONOS" }.rangeCheckOk)
        assertEquals(false, d.first { it.client == "ANDROID_VR" }.rangeCheckOk)
        assertTrue(WebRemix.VERSION.isNotEmpty())
    }
}
