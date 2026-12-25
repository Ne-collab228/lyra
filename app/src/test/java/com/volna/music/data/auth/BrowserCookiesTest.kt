package com.volna.music.data.auth

import com.volna.music.domain.AuthState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Cookie из сохранённого профиля браузера (Windows): поддельный сервер, настоящий Google не используется. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BrowserCookiesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val json = Json { ignoreUnknownKeys = true }
    private val key = ByteArray(32) { it.toByte() }
    private var now = 1_000_000L
    private val old = "SAPISID=key1; __Secure-1PSIDTS=old-ts"
    private val fresh = "SAPISID=key1; __Secure-1PSIDTS=fresh-ts"

    /** Ответ accounts_list в зависимости от присланных cookie. */
    private var server: (String) -> Pair<Int, String> = { 200 to accounts(cookiesOk = true) }
    private var duringRequest: () -> Unit = {}
    private var offline = false

    private fun accounts(cookiesOk: Boolean, name: String = "Имя", byline: String = "me@example.com", pageId: String? = null): String {
        val page = pageId?.let { ""","endpoint":{"tokens":[{"pageIdToken":{"pageId":"$it"}}]}""" }.orEmpty()
        val flag = if (cookiesOk) "1" else "0"
        return """{"responseContext":{"serviceTrackingParams":[{"service":"GFEEDBACK","params":[{"key":"logged_in","value":"$flag"}]}]},""" +
            """"list":[{"accountItem":{"accountName":{"simpleText":"$name"},"accountByline":{"simpleText":"$byline"},"isSelected":true$page}}]}"""
    }

    private class FakeBrowser : SessionBrowser {
        var profile = true
        var revived = 0
        var forgotten = 0
        var onRevive: suspend () -> Boolean = { false }
        override fun ownsCookies() = profile
        var expired = false
        var onAwait: suspend () -> Boolean = { true }
        override fun cookiesExpired() = expired
        override suspend fun awaitFresh(): Boolean = onAwait()
        override suspend fun revive(): Boolean { revived++; return onRevive() }
        override suspend fun forget() { forgotten++; profile = false }
    }

    private val browser = FakeBrowser()
    private var dropped = 0
    private fun file() = File(tmp.root, "s.bin")
    private fun stored() = SessionStore(file(), softwareAesBox(key), json).load()
    private val account = StoredAccount("Имя", email = "me@example.com")

    private fun repo(session: StoredSession = StoredSession(old, visitorData = "vd", account = account)): AuthRepositoryImpl {
        val store = SessionStore(file(), softwareAesBox(key), json)
        store.save(session)
        val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            duringRequest()
            if (offline) throw IOException("нет сети")
            val (code, body) = server(chain.request().header("Cookie").orEmpty())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("m")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }).build()
        return AuthRepositoryImpl(RuntimeEnvironment.getApplication(), http, json, store, clock = { now }, browser = browser, onAccountDropped = { dropped++ })
    }

    private fun waitFor(cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + 3_000
        while (System.currentTimeMillis() < end) { if (cond()) return true; Thread.sleep(10) }
        return cond()
    }

    @Test(timeout = 60_000) fun freshCookiesAreAppliedWithoutChangingIdentity() = runBlocking {
        val r = repo()
        r.awaitRestored()
        val before = r.sessionKey
        assertEquals(CookieRefresh.APPLIED, r.applyBrowserCookies(fresh))
        assertEquals(before, r.sessionKey)
        assertEquals("по этому номеру запрос со старыми cookie повторяется", 1L, r.browserRevision)
        assertEquals(fresh, r.authHeaders()["Cookie"])
        assertEquals(fresh, stored()!!.cookies)
    }

    @Test(timeout = 60_000) fun foreignAccountIsNotApplied() = runBlocking {
        val r = repo()
        r.awaitRestored()
        server = { 200 to accounts(true, name = "Другой", byline = "other@example.com") }
        assertEquals(CookieRefresh.FOREIGN_ACCOUNT, r.applyBrowserCookies("SAPISID=key2"))
        assertEquals(old, stored()!!.cookies)
    }

    @Test(timeout = 60_000) fun sameAccountWithNewSigningKeyIsRecognisedByEmail() = runBlocking {
        val r = repo()
        r.awaitRestored()
        assertEquals(CookieRefresh.APPLIED, r.applyBrowserCookies("SAPISID=key2"))
    }

    @Test(timeout = 60_000) fun brandChannelMustBeStillThere() = runBlocking {
        val r = repo(StoredSession(old, visitorData = "vd", account = StoredAccount("Канал", pageId = "p1")))
        r.awaitRestored()
        server = { 200 to accounts(true, pageId = "p2") }
        assertEquals(CookieRefresh.FOREIGN_ACCOUNT, r.applyBrowserCookies(fresh))
        server = { 200 to accounts(true, pageId = "p1") }
        assertEquals(CookieRefresh.APPLIED, r.applyBrowserCookies(fresh))
        assertEquals("p1", r.authHeaders()["X-Goog-PageId"])
    }

    @Test(timeout = 60_000) fun rejectedOrUncheckableCookiesAreNotApplied() = runBlocking {
        val r = repo()
        r.awaitRestored()
        server = { 200 to accounts(false) }
        assertEquals(CookieRefresh.REJECTED, r.applyBrowserCookies(fresh))
        server = { 401 to "{}" }
        assertEquals(CookieRefresh.REJECTED, r.applyBrowserCookies(fresh))
        offline = true
        assertEquals(CookieRefresh.FAILED, r.applyBrowserCookies(fresh))
        assertTrue(r.state.value is AuthState.LoggedIn)
        assertEquals(old, stored()!!.cookies)
    }

    @Test(timeout = 60_000) fun logoutDoesNotWaitForCheckAndIsNotUndone() = runBlocking {
        val r = repo()
        r.awaitRestored()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        duringRequest = { entered.countDown(); release.await(10, TimeUnit.SECONDS) }
        val check = async(Dispatchers.Default) { r.applyBrowserCookies(fresh) }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        // logout уходит в Dispatchers.Main; главный поток Robolectric здесь занят самим тестом
        Dispatchers.setMain(Dispatchers.Unconfined)
        try {
            withTimeout(5_000) { r.logout() } // проверка всё ещё висит на сервере
        } finally {
            Dispatchers.resetMain()
        }
        assertEquals(AuthState.Guest, r.state.value)
        release.countDown()
        assertEquals(CookieRefresh.NO_SESSION, check.await())
        assertEquals(AuthState.Guest, r.state.value)
        assertFalse(file().exists())
        assertEquals("выход удаляет профиль браузера", 1, browser.forgotten)
    }

    @Test(timeout = 60_000) fun suspectedLossAsksBrowserFirst() = runBlocking {
        val r = repo()
        r.awaitRestored()
        server = { cookie -> 200 to accounts(cookiesOk = "fresh-ts" in cookie) }
        browser.onRevive = { r.applyBrowserCookies(fresh) == CookieRefresh.APPLIED }
        val before = r.sessionKey
        r.verifyAndReportExpired(before)
        assertEquals(1, browser.revived)
        assertTrue(r.state.value is AuthState.LoggedIn)
        assertFalse(r.sessionExpired.value)
        assertEquals(before, r.sessionKey)
    }

    @Test(timeout = 60_000) fun lossIsDeclaredWhenBrowserCannotHelpAndRevivedLater() = runBlocking {
        val r = repo()
        r.awaitRestored()
        server = { cookie -> 200 to accounts(cookiesOk = "fresh-ts" in cookie) }
        r.verifyAndReportExpired(r.sessionKey)
        assertEquals(AuthState.Guest, r.state.value)
        assertTrue(r.sessionExpired.value)
        assertTrue(r.hasKeptSession())
        assertEquals(CookieRefresh.APPLIED, r.applyBrowserCookies(fresh))
        assertTrue(r.state.value is AuthState.LoggedIn)
        assertFalse(r.sessionExpired.value)
        assertFalse(r.sessionExpiredNotice.value)
        assertEquals(r.sessionKey, r.sessionChanges.value)
        assertTrue(waitFor { stored()?.let { it.expiredAt == null && it.cookies == fresh } == true })
    }

    @Test(timeout = 60_000) fun slowBrowserDoesNotBlockChecksOfAnotherAccount() = runBlocking {
        val r = repo()
        r.awaitRestored()
        server = { cookie -> 200 to accounts(cookiesOk = "fresh-ts" in cookie) }
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        browser.onRevive = { entered.complete(Unit); release.await(); false }
        val first = async(Dispatchers.Default) { r.verifyAndReportExpired(r.sessionKey) }
        withTimeout(5_000) { entered.await() }
        r.selectAccount(com.volna.music.domain.model.Account("B"))
        server = { 200 to accounts(cookiesOk = true) }
        withTimeout(5_000) { r.verifyAndReportExpired(r.sessionKey) }
        release.complete(Unit)
        first.await()
        assertTrue(r.state.value is AuthState.LoggedIn)
    }

    @Test(timeout = 60_000) fun startShowsCheckingWhileBrowserIsAsked() = runBlocking {
        server = { cookie -> 200 to accounts(cookiesOk = "fresh-ts" in cookie) }
        val release = CountDownLatch(1)
        browser.onRevive = { release.await(10, TimeUnit.SECONDS); false }
        val r = repo(StoredSession(old, visitorData = "vd", account = account, expiredAt = 5))
        r.awaitRestored()
        assertTrue(waitFor { browser.revived == 1 })
        assertTrue(r.sessionChecking.value)
        release.countDown()
        assertTrue(waitFor { !r.sessionChecking.value && r.sessionExpired.value })
    }

    @Test(timeout = 60_000) fun expiredSessionFromFileIsRevivedAtStartWithoutNotice() = runBlocking {
        server = { cookie -> 200 to accounts(cookiesOk = "fresh-ts" in cookie) }
        lateinit var r: AuthRepositoryImpl
        val ready = CountDownLatch(1)
        browser.onRevive = { ready.await(); r.applyBrowserCookies(fresh) == CookieRefresh.APPLIED }
        r = repo(StoredSession(old, visitorData = "vd", account = account, expiredAt = 5))
        ready.countDown()
        assertTrue(waitFor { r.state.value is AuthState.LoggedIn })
        assertFalse(r.sessionExpiredNotice.value)
    }

    @Test(timeout = 60_000) fun responsesDoNotOverwriteBoundCookiesOwnedByBrowser() = runBlocking {
        val r = repo()
        r.awaitRestored()
        r.updateCookies(listOf("__Secure-1PSIDTS=from-response; Path=/", "__Secure-3PSIDRTS=x; Path=/", "SIDCC=a; Path=/"))
        assertEquals("$old; SIDCC=a", stored()!!.cookies)
        // сразу после обновления из профиля не берётся ничего: это могут быть ответы на старые запросы
        r.applyBrowserCookies(fresh)
        r.updateCookies(listOf("SIDCC=late; Path=/"))
        assertEquals(fresh, stored()!!.cookies)
        now += 61_000
        r.updateCookies(listOf("SIDCC=b; Path=/"))
        assertEquals("$fresh; SIDCC=b", stored()!!.cookies)
        // без профиля — как раньше
        browser.profile = false
        r.updateCookies(listOf("__Secure-1PSIDTS=rot; Path=/"))
        assertTrue("__Secure-1PSIDTS=rot" in stored()!!.cookies)
    }

    @Test(timeout = 60_000) fun requestHeadersWaitForFreshCookies() = runBlocking {
        val r = repo()
        r.awaitRestored()
        browser.onAwait = { r.applyBrowserCookies(fresh) == CookieRefresh.APPLIED }
        assertEquals(fresh, r.authHeaders()["Cookie"])
    }

    /** Lyra открыли после перерыва, а браузер не отвечает: это не потеря входа. */
    @Test(timeout = 60_000) fun guestAnswerWithExpiredCookiesDoesNotLoseSession() = runBlocking {
        ShadowLog.clear()
        val r = repo()
        r.awaitRestored()
        var asked = 0
        server = { cookie -> asked++; 200 to accounts(cookiesOk = "fresh-ts" in cookie) }
        browser.expired = true
        r.verifyAndReportExpired(r.sessionKey)
        assertTrue(r.state.value is AuthState.LoggedIn)
        assertFalse(r.sessionExpired.value)
        assertFalse(r.sessionExpiredNotice.value)
        assertEquals(1, browser.revived)
        assertEquals("до ответа браузера сервер незачем спрашивать", 1, asked)
        assertTrue(ShadowLog.getLogs().none { "подозрение на потерю входа;" in it.msg })
        // браузер ответил «вход не действует»: теперь это настоящая потеря
        browser.expired = false
        now += 61_000
        r.verifyAndReportExpired(r.sessionKey)
        assertEquals(AuthState.Guest, r.state.value)
        assertTrue(r.sessionExpired.value)
        assertEquals("потеря входа кэш не стирает", 0, dropped)
    }

    @Test(timeout = 60_000) fun screensAreToldWhenCookiesArriveLate() = runBlocking {
        val r = repo()
        r.awaitRestored()
        var told = 0
        val listening = launch(Dispatchers.Unconfined) { r.cookiesRecovered.collect { told++ } }
        r.applyBrowserCookies(fresh)
        assertEquals("никто не ждал впустую — перечитывать нечего", 0, told)
        now += 120_000
        // PSIDRTS истёк, но ждать по расписанию было незачем: плановое обновление экраны не перезагружает
        browser.expired = true
        r.authHeaders()
        r.applyBrowserCookies(fresh)
        assertEquals(0, told)
        browser.onAwait = { false }
        r.authHeaders()
        r.applyBrowserCookies(fresh)
        assertEquals(1, told)
        listening.cancel()
    }

    @Test(timeout = 60_000) fun accountDataIsDroppedOnAccountChangeAndLogout() = runBlocking {
        val r = repo()
        r.awaitRestored()
        r.applyBrowserCookies(fresh)
        assertEquals(0, dropped)
        r.selectAccount(com.volna.music.domain.model.Account("B"))
        assertEquals(1, dropped)
        r.completeLogin("SAPISID=key9")
        assertEquals("до новых cookie и ещё раз, когда аккаунт сменился", 3, dropped)
        Dispatchers.setMain(Dispatchers.Unconfined)
        try {
            r.logout()
        } finally {
            Dispatchers.resetMain()
        }
        assertEquals(4, dropped)
    }

    @Test(timeout = 60_000) fun streamRequestsDoNotWaitLongForCookies() = runBlocking {
        val r = repo()
        r.awaitRestored()
        browser.onAwait = { kotlinx.coroutines.delay(60_000); true }
        val started = System.nanoTime()
        withContext(CookieWaitLimit(300)) {
            repeat(5) { assertEquals(old, r.authHeaders()["Cookie"]) }
        }
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue("потолок общий на все запросы: $ms мс", ms in 250..2_000)
        // потолок вышел, а ждать нечего — это не «не дождались»
        var told = 0
        val listening = launch(Dispatchers.Unconfined) { r.cookiesRecovered.collect { told++ } }
        r.applyBrowserCookies(fresh)
        assertEquals("о просроченных, не дождавшись, сообщается один раз", 1, told)
        browser.onAwait = { true }
        withContext(CookieWaitLimit(0)) { r.authHeaders() }
        r.applyBrowserCookies(fresh)
        assertEquals(1, told)
        listening.cancel()
    }

    @Test(timeout = 60_000) fun journalHasNoValuesOrIdentity() = runBlocking {
        ShadowLog.clear()
        val r = repo()
        r.awaitRestored()
        server = { cookie -> 200 to accounts(cookiesOk = "fresh-ts" in cookie) }
        r.verifyAndReportExpired(r.sessionKey)
        r.applyBrowserCookies(fresh)
        val text = ShadowLog.getLogs().filter { it.tag == "VolnaAuth" }.joinToString("\n") { it.msg }
        for (secret in listOf("key1", "old-ts", "fresh-ts", "example.com", "Имя")) assertFalse(text, secret in text)
        assertNull(r.sessionChanges.value?.takeIf { '@' in it })
    }
}
