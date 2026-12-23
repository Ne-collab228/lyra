package com.volna.music.data.auth

import com.volna.music.domain.AuthState
import com.volna.music.domain.model.Account
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AuthRepositoryRaceTest {
    @get:Rule val tmp = TemporaryFolder()
    private val json = Json { ignoreUnknownKeys = true }
    private val key = ByteArray(32) { it.toByte() }
    private val cookies = "SAPISID=abc; SID=1"

    private var probeCode = 200
    private var probeBody = "{}"
    private var probes = 0
    private var offline = false
    private var hold: java.util.concurrent.CountDownLatch? = null
    private var now = 1_000_000L

    private fun http() = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        probes++
        hold?.await()
        if (offline) throw IOException("нет сети")
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(probeCode).message("m")
            .body(probeBody.toResponseBody("application/json".toMediaType())).build()
    }).build()

    private fun file() = File(tmp.root, "s.bin")

    private fun repo(box: SecretBox = softwareAesBox(key), saved: Boolean = true): AuthRepositoryImpl {
        val store = SessionStore(file(), box, json)
        if (saved) store.save(StoredSession(cookies, visitorData = "vd", account = StoredAccount("A")))
        return AuthRepositoryImpl(RuntimeEnvironment.getApplication(), http(), json, store, clock = { now })
    }

    private fun stored() = SessionStore(file(), softwareAesBox(key), json).load()

    private fun guest(loggedIn: String) =
        """{"responseContext":{"serviceTrackingParams":[{"service":"GFEEDBACK","params":[{"key":"logged_in","value":"$loggedIn"}]}]}}"""

    @Test fun guestAnswerOfProbeExpiresSession() = runBlocking {
        val r = repo()
        r.awaitRestored()
        probeBody = guest("1")
        r.verifyAndReportExpired(r.sessionKey)
        assertTrue(r.state.value is AuthState.LoggedIn)
        probeBody = guest("0")
        now += 61_000
        r.verifyAndReportExpired(r.sessionKey)
        assertEquals(AuthState.Guest, r.state.value)
        assertTrue(r.sessionExpired.value)
        assertTrue(r.sessionExpiredNotice.value)
        assertNull(r.sessionChanges.value)
    }

    @Test fun serverErrorsAndIpBlockKeepSession() = runBlocking {
        val r = repo()
        r.awaitRestored()
        for ((code, body) in listOf(500 to "{}", 429 to "{}", 403 to "<html>Sorry</html>", 200 to "<html>captive portal</html>")) {
            probeCode = code; probeBody = body
            now += 61_000
            r.verifyAndReportExpired(r.sessionKey)
            assertTrue("$code $body", r.state.value is AuthState.LoggedIn)
        }
        assertNull(stored()!!.expiredAt)
    }

    @Test fun lostLoginIsStillReportedAfterRestart() = runBlocking {
        val first = repo()
        first.awaitRestored()
        probeBody = guest("0")
        first.verifyAndReportExpired(first.sessionKey)
        assertTrue(waitFor { stored()?.expiredAt != null })

        probes = 0
        val second = repo(saved = false)
        second.awaitRestored()
        assertEquals(AuthState.Guest, second.state.value)
        assertTrue("после перезапуска пользователь не стал гостем молча", waitFor { second.sessionExpiredNotice.value })
        assertTrue(second.sessionExpired.value)
        assertEquals(1, probes)
        Thread.sleep(100)
        assertEquals(AuthState.Guest, second.state.value)
        assertTrue("файл сессии цел", file().exists())

        // отказ оказался временным: следующий запуск возвращает вход сам
        probeBody = guest("1")
        val third = repo(saved = false)
        assertTrue(waitFor { third.state.value is AuthState.LoggedIn })
        assertFalse(third.sessionExpired.value)
        assertTrue(waitFor { stored()?.expiredAt == null })
    }

    @Test fun setCookiesOfPreviousSessionAreIgnored() = runBlocking {
        val r = repo()
        r.awaitRestored()
        val oldKey = r.sessionKey
        r.completeLogin("SAPISID=second", "vd2", null)
        r.updateCookies(listOf("__Secure-1PSIDTS=stale; Path=/"), oldKey)
        assertFalse(stored()!!.cookies.contains("stale"))
    }

    @Test fun reloginIntoSameAccountChangesSessionButNotState() = runBlocking {
        probeBody = "{}"
        val r = repo()
        r.awaitRestored()
        r.completeLogin("SAPISID=one", "vd", null)
        val state = r.state.value
        val session = r.sessionChanges.value
        r.completeLogin("SAPISID=two", "vd", null)
        assertEquals(state, r.state.value)
        assertNotNull(r.sessionChanges.value)
        assertTrue(session != r.sessionChanges.value)
    }

    @Test fun journalHasNoSecrets() = runBlocking {
        org.robolectric.shadows.ShadowLog.clear()
        probeBody = """{"actions":[{"accountItem":{"accountName":{"simpleText":"Secretname"},"accountByline":{"simpleText":"secret@example.com"},"isSelected":true}}]}"""
        val r = repo(saved = false)
        r.awaitRestored()
        r.completeLogin("SAPISID=secretsapisid; __Secure-1PSIDTS=secretsidts", "secretvisitor", "secretsync")
        r.updateCookies(listOf("__Secure-1PSIDTS=secretrotated; Path=/; Max-Age=600"))
        probeCode = 503
        r.verifyAndReportExpired(r.sessionKey)
        probeCode = 200; probeBody = guest("0")
        now += 61_000                                // прошлая неудачная проверка уже не в счёт
        r.verifyAndReportExpired(r.sessionKey)
        val log = org.robolectric.shadows.ShadowLog.getLogs().filter { it.tag == "VolnaAuth" }
            .joinToString("\n") { it.msg + (it.throwable?.toString() ?: "") }
        for (expected in listOf("SAPISID", "__Secure-1PSIDTS", "вход выполнен", "HTTP 503", "признак: logged_in=0", "вход прожил 0 ч 1 мин"))
            assertTrue("$expected нет в: $log", log.contains(expected))
        for (secret in listOf("secretsapisid", "secretsidts", "secretrotated", "secretvisitor", "secretsync", "secret@", "Secretname", "http://", "https://", "?"))
            assertFalse("$secret попал в журнал: $log", log.contains(secret))
    }

    private fun deadSession() = SessionStore(file(), softwareAesBox(key), json)
        .save(StoredSession(cookies, visitorData = "vd", account = StoredAccount("A"), expiredAt = 5))

    @Test fun restoredLoginThatWorksNeverShowsExpired() = runBlocking {
        deadSession()
        probeBody = guest("1")
        hold = java.util.concurrent.CountDownLatch(1)
        val r = repo(saved = false)
        r.awaitRestored()
        assertTrue(waitFor { probes == 1 })
        assertFalse("до ответа проверки сообщать не о чем", r.sessionExpired.value)
        assertFalse(r.sessionExpiredNotice.value)
        hold!!.countDown()
        assertTrue(waitFor { r.state.value is AuthState.LoggedIn })
        assertFalse(r.sessionExpired.value)
        assertFalse(r.sessionExpiredNotice.value)
    }

    @Test fun restoredDeadLoginWithoutNetworkShowsStateWithoutMessage() = runBlocking {
        deadSession()
        offline = true
        val r = repo(saved = false)
        assertTrue(waitFor { r.sessionExpired.value })
        assertFalse(r.sessionExpiredNotice.value)
        assertEquals(AuthState.Guest, r.state.value)
    }

    @Test fun restoredDeadLoginWithHangingProbeShowsStateInAFewSeconds() = runBlocking {
        deadSession()
        probeBody = guest("0")
        hold = java.util.concurrent.CountDownLatch(1)
        val r = repo(saved = false)
        assertTrue(waitFor(8_000) { r.sessionExpired.value })
        assertFalse(r.sessionExpiredNotice.value)
        hold!!.countDown()
        assertTrue("отказ всё же пришёл — теперь сообщаем", waitFor { r.sessionExpiredNotice.value })
    }

    @Test fun deadLoginCanBeForgotten() = runBlocking {
        deadSession()
        probeBody = guest("0")
        val r = repo(saved = false)
        assertTrue(waitFor { r.sessionExpiredNotice.value })
        kotlinx.coroutines.Dispatchers.setMain(kotlinx.coroutines.Dispatchers.Unconfined)
        try { r.logout() } finally { kotlinx.coroutines.Dispatchers.resetMain() }
        assertFalse("файл сессии удалён", file().exists())
        assertFalse(r.sessionExpired.value)
        assertFalse(r.sessionExpiredNotice.value)
        probes = 0
        val next = repo(saved = false)
        next.awaitRestored()
        Thread.sleep(100)
        assertEquals(0, probes)
        assertFalse(next.sessionExpired.value)
    }

    @Test fun burstOfGuestAnswersProbesOnceAMinute() = runBlocking {
        val r = repo()
        r.awaitRestored()
        for (failure in listOf(false, true)) {
            offline = failure
            probeBody = guest("1")
            now += 61_000
            probes = 0
            repeat(5) { r.verifyAndReportExpired(r.sessionKey) }
            assertEquals("проверка не удалась=$failure", 1, probes)
        }
        offline = false
        probeBody = guest("0")
        now += 59_000
        r.verifyAndReportExpired(r.sessionKey)
        assertEquals(1, probes)
        now += 2_000
        r.verifyAndReportExpired(r.sessionKey)
        assertEquals(AuthState.Guest, r.state.value)
    }

    @Test fun newSessionIsProbedAtOnce() = runBlocking {
        val r = repo()
        r.awaitRestored()
        r.verifyAndReportExpired(r.sessionKey)
        r.selectAccount(Account("B"))
        probes = 0
        probeCode = 401
        r.verifyAndReportExpired(r.sessionKey)
        assertEquals(1, probes)
        assertEquals(AuthState.Guest, r.state.value)
    }

    @Test fun frequentCookieChangesAreLoggedOnceAnHour() = runBlocking {
        val r = repo()
        r.awaitRestored()
        org.robolectric.shadows.ShadowLog.clear()
        var n = 0
        suspend fun rotate() {
            n++
            r.updateCookies(listOf("SIDCC=a$n; Path=/", "__Secure-1PSIDCC=b$n; Path=/", "__Secure-1PSIDTS=c$n; Path=/", "__Secure-3PSIDRTS=d$n; Path=/"))
        }
        fun times(name: String) = org.robolectric.shadows.ShadowLog.getLogs()
            .count { it.tag == "VolnaAuth" && it.msg.startsWith("куки от сервера") && "$name (" in it.msg }
        repeat(3) { rotate(); now += 60_000 }
        assertEquals(1, times("SIDCC"))
        assertEquals(1, times("__Secure-1PSIDCC"))
        assertEquals(3, times("__Secure-1PSIDTS"))
        assertEquals(3, times("__Secure-3PSIDRTS"))
        now += 3_600_000
        rotate()
        assertEquals(2, times("SIDCC"))
    }

    private fun waitFor(timeoutMs: Long = 3000, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) { if (cond()) return true; Thread.sleep(10) }
        return cond()
    }

    @Test fun updateCookiesAfterExpiryDoesNotResurrectSessionFile() = runBlocking {
        val r = repo()
        r.awaitRestored()
        assertTrue(r.state.value is AuthState.LoggedIn)
        r.reportSessionExpired()
        r.updateCookies(listOf("SAPISID=new; Path=/"))
        assertTrue("вход помечен недействительным", waitFor { stored()?.expiredAt != null })
        Thread.sleep(100)
        assertFalse("старый ответ не подмешал cookie", stored()!!.cookies.contains("new"))
        assertEquals(AuthState.Guest, r.state.value)
        assertNull(r.sessionKey)
    }

    @Test fun updateCookiesRotatesCookiesWhenSessionAlive() = runBlocking {
        val r = repo()
        r.awaitRestored()
        r.updateCookies(listOf("__Secure-1PSIDTS=rot; Path=/"))
        val saved = SessionStore(file(), softwareAesBox(key), json).load()
        assertTrue(saved!!.cookies.contains("__Secure-1PSIDTS=rot"))
    }

    @Test fun staleSessionKeyIsIgnoredAfterAccountSwitch() = runBlocking {
        val r = repo()
        r.awaitRestored()
        val oldKey = r.sessionKey
        assertNotNull(oldKey)
        r.selectAccount(Account("B"))                // «перелогин»: личность сессии сменилась
        assertTrue(r.sessionKey != oldKey)
        probeCode = 401
        r.verifyAndReportExpired(oldKey)             // 401 от запроса со старой сессией
        assertEquals(0, probes)
        assertTrue(r.state.value is AuthState.LoggedIn)
    }

    @Test fun expiryNeedsConfirmationByProbe() = runBlocking {
        val r = repo()
        r.awaitRestored()
        probeCode = 503                              // проба не подтвердила — сессию не трогаем
        r.verifyAndReportExpired(r.sessionKey)
        assertTrue(r.state.value is AuthState.LoggedIn)
        probeCode = 200; probeBody = "{}"
        now += 61_000
        r.verifyAndReportExpired(r.sessionKey)
        assertTrue(r.state.value is AuthState.LoggedIn)
        now += 61_000
        probeCode = 403                              // проба подтвердила
        r.verifyAndReportExpired(r.sessionKey)
        assertEquals(AuthState.Guest, r.state.value)
        assertTrue(r.sessionExpired.value)
    }

    @Test fun slowKeystoreDoesNotBlockRequestsForLong() = runBlocking {
        val slow = object : SecretBox {
            override fun encrypt(plain: ByteArray) = plain
            override fun decrypt(blob: ByteArray): ByteArray { Thread.sleep(6_000); throw IOException("keystore busy") }
        }
        file().writeBytes(ByteArray(40) { 3 })   // файл есть, но Keystore «занят»
        val r = repo(slow, saved = false)
        val t0 = System.currentTimeMillis()
        r.awaitRestored()
        val dt = System.currentTimeMillis() - t0
        assertTrue("ожидание ограничено ~2 с, было $dt мс", dt in 1_500..4_500)
        assertEquals(AuthState.Guest, r.state.value)
    }
}
