package com.volna.music.data.auth

import com.volna.music.domain.AuthState
import com.volna.music.domain.model.Account
import kotlinx.coroutines.runBlocking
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
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
class AuthRepositoryRaceTest {
    @get:Rule val tmp = TemporaryFolder()
    private val json = Json { ignoreUnknownKeys = true }
    private val key = ByteArray(32) { it.toByte() }
    private val cookies = "SAPISID=abc; SID=1"

    private var probeCode = 200
    private var probeBody = "{}"
    private var probes = 0

    private fun http() = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        probes++
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(probeCode).message("m")
            .body(probeBody.toResponseBody("application/json".toMediaType())).build()
    }).build()

    private fun file() = File(tmp.root, "s.bin")

    private fun repo(box: SecretBox = softwareAesBox(key), saved: Boolean = true): AuthRepositoryImpl {
        val store = SessionStore(file(), box, json)
        if (saved) store.save(StoredSession(cookies, visitorData = "vd", account = StoredAccount("A")))
        return AuthRepositoryImpl(RuntimeEnvironment.getApplication(), http(), json, store)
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
        assertTrue("файл сессии удалён", waitFor { !file().exists() })
        Thread.sleep(100)
        assertFalse("и не воскрес", file().exists())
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
        r.verifyAndReportExpired(r.sessionKey)
        assertTrue(r.state.value is AuthState.LoggedIn)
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
