package com.volna.music.desktop.data

import com.volna.music.data.auth.CookieRefresh
import com.volna.music.desktop.platform.BrowserRefresh
import com.volna.music.desktop.platform.KeptBrowser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

private const val SECRET = "s3cr3t-cookie-value"
private const val MIN = 60_000L

class SessionKeeperTest {
    private class FakeBrowser : KeptBrowser {
        @Volatile var profile = true
        @Volatile var last: Long? = null
        var result: suspend () -> BrowserRefresh = { BrowserRefresh.Cookies("SAPISID=$SECRET") }
        @Volatile var launches = 0
        @Volatile var forgotten = 0
        @Volatile var stopped = 0
        @Volatile var discarded = 0
        var pending = false
        override fun hasProfile() = profile
        override suspend fun refresh(): BrowserRefresh { launches++; return result() }
        override fun lastRefreshAt() = last
        override fun markRefreshed(at: Long) { last = at }
        override suspend fun adopt(): Boolean { val had = pending; pending = false; if (had) { profile = true; last = null }; return had }
        override suspend fun discardPending() { if (pending) discarded++; pending = false }
        override suspend fun forget() { forgotten++; profile = false }
        override fun stopNow(budgetMs: Long) { stopped++ }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val browser = FakeBrowser()
    private val logs = CopyOnWriteArrayList<String>()
    private val applied = CopyOnWriteArrayList<String>()
    private var answer = CookieRefresh.APPLIED
    private var kept = true
    private var saved = true
    @Volatile private var now = 1_000_000L
    private val keeper = SessionKeeper(browser, scope, { logs += it }, clock = { now }).also {
        it.attach(SessionKeeper.Target({ c -> if (answer == CookieRefresh.APPLIED) applied += c; answer }, { kept }, { saved }))
    }

    @After fun tearDown() { scope.cancel() }

    @Test(timeout = 60_000) fun refreshesWhenOldAndThenEveryInterval() = runBlocking {
        keeper.tick()
        assertEquals("давности нет — обновляем при запуске", 1, browser.launches)
        repeat(19) { now += MIN; keeper.tick() }
        assertEquals(1, browser.launches)
        now += MIN; keeper.tick()
        assertEquals(2, browser.launches)
        assertEquals(2, applied.size)
    }

    @Test(timeout = 60_000) fun freshProfileIsNotOpenedAtStart() = runBlocking {
        browser.last = now - 5 * MIN
        keeper.tick()
        assertEquals(0, browser.launches)
    }

    @Test(timeout = 60_000) fun afterSleepRefreshesAtOnceAndForgetsBackoff() = runBlocking {
        browser.result = { BrowserRefresh.Failed("page_not_opened") }
        repeat(4) { keeper.tick(); now += 30_000; }
        val before = browser.launches
        browser.result = { BrowserRefresh.Cookies("SAPISID=$SECRET") }
        now += 8 * 3_600_000L
        keeper.tick()
        assertEquals(before + 1, browser.launches)
        assertEquals(1, applied.size)
    }

    @Test(timeout = 60_000) fun onlyOneLaunchAtATime() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        browser.result = { gate.await(); BrowserRefresh.Cookies("SAPISID=$SECRET") }
        val calls = List(5) { async(Dispatchers.Default) { keeper.revive() } }
        delay(200)
        gate.complete(Unit)
        assertTrue(calls.map { it.await() }.all { it })
        assertEquals(1, browser.launches)
        assertTrue("только что обновлено: без нового запуска", keeper.revive())
        assertEquals(1, browser.launches)
    }

    @Test(timeout = 60_000) fun pausesGrowAfterFailures() = runBlocking {
        browser.result = { BrowserRefresh.Failed("page_not_opened") }
        val at = mutableListOf<Long>()
        val start = now
        var seen = 0
        repeat(240) { // два часа шагами по 30 с
            keeper.tick()
            if (browser.launches != seen) { seen = browser.launches; at += (now - start) / 1000 }
            now += 30_000
        }
        assertEquals(listOf(0L, 60, 180, 480, 1380, 3180, 4980, 6780), at)
    }

    @Test(timeout = 60_000) fun suspicionDoesNotBypassBackoff() = runBlocking {
        browser.result = { BrowserRefresh.Failed("no_browser") }
        repeat(10) { assertFalse(keeper.revive()) }
        assertEquals(1, browser.launches)
    }

    @Test(timeout = 60_000) fun givesUpAfterThreeSignedOutAnswers() = runBlocking {
        browser.result = { BrowserRefresh.SignedOut }
        repeat(100) { keeper.tick(); keeper.revive(); now += MIN }
        assertEquals(SessionKeeper.GIVE_UP_AFTER, browser.launches)
    }

    @Test(timeout = 60_000) fun foreignAccountIsNeverAppliedAndStopsRetrying() = runBlocking {
        answer = CookieRefresh.FOREIGN_ACCOUNT
        repeat(100) { keeper.tick(); now += MIN }
        assertEquals(SessionKeeper.GIVE_UP_AFTER, browser.launches)
        assertTrue(applied.isEmpty())
        assertEquals(null, browser.last)
    }

    @Test(timeout = 60_000) fun guestOrUnsavedSessionOpensNothing() = runBlocking {
        kept = false
        keeper.tick()
        browser.profile = false
        kept = true
        keeper.tick()
        assertFalse(keeper.revive())
        assertEquals(0, browser.launches)
    }

    @Test(timeout = 60_000) fun profileWithoutSavedSessionIsRemovedAtStart() = runBlocking {
        saved = false; kept = false
        keeper.start()
        withTimeout(5_000) { while (browser.forgotten == 0) delay(10) }
        assertEquals(0, browser.launches)
    }

    @Test(timeout = 60_000) fun logoutDuringRefreshCancelsItAndDeletesProfile() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        browser.result = { entered.complete(Unit); delay(60_000); BrowserRefresh.Cookies("SAPISID=$SECRET") }
        val waiting = async(Dispatchers.Default) { keeper.revive() }
        withTimeout(5_000) { entered.await() }
        withTimeout(5_000) { keeper.forget() }
        assertFalse(waiting.await())
        assertEquals(1, browser.forgotten)
        assertTrue(applied.isEmpty())
        assertFalse(keeper.revive())
    }

    @Test(timeout = 60_000) fun logoutDoesNotWaitForCheckThatCannotBeCancelled() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = java.util.concurrent.CountDownLatch(1)
        val stuck = SessionKeeper(browser, scope, { logs += it }, clock = { now })
        stuck.attach(SessionKeeper.Target({ entered.complete(Unit); release.await(); CookieRefresh.APPLIED }, { true }, { true }))
        val waiting = async(Dispatchers.Default) { stuck.revive() }
        withTimeout(5_000) { entered.await() }
        withTimeout(5_000) { stuck.forget() }
        assertEquals(1, browser.forgotten)
        release.countDown()
        assertFalse(withTimeout(5_000) { waiting.await() })
        assertEquals("итог отменённого запуска не учитывается", null, browser.last)
    }

    @Test(timeout = 60_000) fun nothingStartsDuringLoginAndAdoptResetsState() = runBlocking {
        browser.result = { BrowserRefresh.SignedOut }
        repeat(5) { keeper.tick(); now += 10 * MIN }
        keeper.beginLogin()
        assertFalse(keeper.revive())
        browser.pending = true
        keeper.adopt()
        keeper.discardPending()
        keeper.endLogin()
        assertEquals(0, browser.discarded)
        assertEquals(now, browser.last)
        browser.result = { BrowserRefresh.Cookies("SAPISID=$SECRET") }
        now += 21 * MIN
        keeper.tick()
        assertEquals(1, applied.size)
    }

    @Test(timeout = 60_000) fun closingDuringRefreshStopsBrowserAndStartsNothingNew() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        browser.result = { entered.complete(Unit); delay(60_000); BrowserRefresh.Cookies("SAPISID=$SECRET") }
        val waiting = async(Dispatchers.Default) { keeper.revive() }
        withTimeout(5_000) { entered.await() }
        keeper.close(500)
        assertFalse(withTimeout(5_000) { waiting.await() })
        now += 3_600_000
        keeper.tick()
        assertEquals(1, browser.stopped)
        assertEquals(1, browser.launches)
        assertTrue(applied.isEmpty())
        assertEquals("профиль при закрытии не удаляется", 0, browser.forgotten)
    }

    @Test(timeout = 60_000) fun journalHasNoSecrets() = runBlocking {
        keeper.tick()
        now += 30 * MIN
        answer = CookieRefresh.REJECTED
        keeper.tick()
        now += 30 * MIN
        browser.result = { error("SAPISID=$SECRET user@example.com") }
        keeper.tick()
        assertTrue(logs.size >= 6)
        assertTrue(logs.joinToString(), logs.none { SECRET in it || '@' in it })
    }
}
