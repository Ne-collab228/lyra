package com.volna.music.desktop.data

import android.content.Context
import com.volna.music.data.auth.AesGcmBox
import com.volna.music.data.auth.AuthRepositoryImpl
import com.volna.music.data.auth.SessionStore
import com.volna.music.data.auth.StoredAccount
import com.volna.music.data.auth.StoredSession
import com.volna.music.desktop.debug.DemoMusic
import com.volna.music.desktop.platform.BrowserRefresh
import com.volna.music.desktop.platform.KeptBrowser
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.model.PlaylistSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.spec.SecretKeySpec

private const val MIN = 60_000L

/** Настоящие репозиторий входа и удержание входа вместе; браузер, сервер и часы поддельные. */
class SignInCycleTest {
    @get:Rule val tmp = TemporaryFolder()
    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var now = 10_000_000L
    @Volatile private var name = "Первый"
    @Volatile private var duringAccounts: () -> Unit = {}

    @After fun tearDown() { scope.cancel() }

    private class Browser(private val now: () -> Long) : KeptBrowser {
        var last: Long? = now() - MIN
        var expires: Long? = now() + 9 * MIN
        var launches = 0
        override fun hasProfile() = true
        override suspend fun refresh(onFresh: (BrowserRefresh.Cookies) -> Unit): BrowserRefresh {
            launches++
            val cookies = BrowserRefresh.Cookies("SAPISID=key; __Secure-1PSIDRTS=$launches", now() + 10 * MIN)
            onFresh(cookies)
            delay(20)
            return cookies
        }
        override fun lastRefreshAt() = last
        override fun cookieExpiresAt() = expires
        override fun markRefreshed(at: Long, cookieExpiresAt: Long?) { last = at; expires = cookieExpiresAt }
        override suspend fun adopt() = false
        override suspend fun discardPending() {}
        override suspend fun forget() {}
        override fun stopNow(budgetMs: Long) {}
    }

    private val browser = Browser { now }

    private fun answer(): String =
        """{"responseContext":{"visitorData":"vd","serviceTrackingParams":[{"service":"GFEEDBACK","params":[{"key":"logged_in","value":"1"}]}]},""" +
            """"list":[{"accountItem":{"accountName":{"simpleText":"$name"},"accountByline":{"simpleText":"$name@example.invalid"},"isSelected":true}}]}"""

    private fun signIn(onAccountDropped: () -> Unit = {}): Pair<AuthRepositoryImpl, SessionKeeper> {
        val store = SessionStore(File(tmp.root, "session.bin"), AesGcmBox { SecretKeySpec(ByteArray(32), "AES") }, json)
        store.save(StoredSession("SAPISID=key", visitorData = "vd", account = StoredAccount("Первый", "Первый@example.invalid")))
        val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            if ("accounts_list" in chain.request().url.encodedPath) duringAccounts()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("ok")
                .body(answer().toResponseBody("application/json".toMediaType())).build()
        }).build()
        val keeper = SessionKeeper(browser, scope, {}, clock = { now })
        val auth = AuthRepositoryImpl(
            Context(tmp.root), http, json, store, clock = { now }, browser = keeper, onAccountDropped = onAccountDropped,
        )
        keeper.attach(SessionKeeper.Target(auth::applyBrowserCookies, auth::hasKeptSession, auth::hasSavedSession, { auth.sessionExpired.value }))
        return auth to keeper
    }

    /**
     * Обычная работа: PSIDRTS живёт 10 минут, обновление раз в 20, половину времени cookie формально просрочены.
     * Экраны при этом перечитывать незачем.
     */
    @Test(timeout = 60_000) fun openAppNeverReloadsScreensBecauseOfCookieTerm() = runBlocking {
        val (auth, keeper) = signIn()
        auth.awaitRestored()
        var reloads = 0
        val listening = launch(Dispatchers.Unconfined) { auth.cookiesRecovered.collect { reloads++ } }
        var expiredRequests = 0
        repeat(200) { // 100 минут шагами по полминуты
            now += MIN / 2
            keeper.tick()
            delay(5)
            if (keeper.cookiesExpired()) expiredRequests++
            auth.authHeaders()
        }
        listening.cancel()
        assertTrue("обновлений по расписанию: ${browser.launches}", browser.launches in 4..5)
        assertTrue("окно 10–20 минут пройдено: $expiredRequests", expiredRequests > 60)
        assertEquals(0, reloads)
        assertFalse(auth.sessionExpired.value)
    }

    /** Пока идёт вход поверх другого аккаунта, запросы уже с новыми cookie, а аккаунтом числится прежний. */
    @Test(timeout = 60_000) fun answerForNewAccountIsNotKeptUnderTheOldOne() = runBlocking {
        val cache = LibraryCache(File(tmp.root, "cache"), {})
        val (auth, _) = signIn(onAccountDropped = cache::clear)
        auth.awaitRestored()
        val net = object : MusicRepository by DemoMusic() {
            override suspend fun libraryPlaylists() = listOf(PlaylistSummary("p", "список-второго"))
        }
        val repo = CachingMusicRepository(net, auth, cache)
        var asked = false
        name = "Второй"
        duringAccounts = {
            if (!asked) {
                asked = true
                runBlocking { repo.libraryPlaylists() }
                assertTrue("в этом окне ответ ещё сохраняется", File(tmp.root, "cache/library.json").isFile)
            }
        }
        auth.completeLogin("SAPISID=second", "vd", null)
        assertTrue(asked)
        val file = File(tmp.root, "cache/library.json")
        assertFalse(file.isFile && "список-второго" in file.readText())
    }
}
