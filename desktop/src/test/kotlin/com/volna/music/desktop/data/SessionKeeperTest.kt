package com.volna.music.desktop.data

import com.volna.music.data.auth.CookieRefresh
import com.volna.music.desktop.platform.BrowserRefresh
import com.volna.music.desktop.platform.KeptBrowser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
        /** Отдаётся до закрытия браузера (тогда [result] — это чтение перед закрытием). */
        @Volatile var early: BrowserRefresh.Cookies? = null
        override suspend fun refresh(onFresh: (BrowserRefresh.Cookies) -> Unit): BrowserRefresh { launches++; early?.let(onFresh); return result() }
        override fun lastRefreshAt() = last
        @Volatile var expires: Long? = null
        override fun cookieExpiresAt() = expires
        override fun markRefreshed(at: Long, cookieExpiresAt: Long?) { last = at; expires = cookieExpiresAt }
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
    @Volatile private var lost = false
    @Volatile private var now = 1_000_000L
    private val keeper = SessionKeeper(browser, scope, { logs += it }, clock = { now }).also {
        it.attach(SessionKeeper.Target({ c -> if (answer == CookieRefresh.APPLIED) applied += c; answer }, { kept }, { saved }, { lost }))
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

    @Test(timeout = 60_000) fun shortCookieTermDoesNotChangeSchedule() = runBlocking {
        browser.result = { BrowserRefresh.Cookies("SAPISID=$SECRET", now + 2 * MIN) }
        keeper.tick()
        repeat(19) { now += MIN; keeper.tick() }
        assertEquals(1, browser.launches)
        now += MIN; keeper.tick()
        assertEquals(2, browser.launches)
    }

    @Test(timeout = 60_000) fun lostSessionIsRefreshedAtOnceWithPausesAndLimit() = runBlocking {
        browser.last = now
        keeper.tick()
        assertEquals(0, browser.launches)
        lost = true
        answer = CookieRefresh.REJECTED
        keeper.tick()
        assertEquals(1, browser.launches)
        keeper.tick()
        assertEquals("пауза после неудачи действует", 1, browser.launches)
        repeat(200) { now += MIN; keeper.tick() }
        assertEquals(SessionKeeper.GIVE_UP_AFTER, browser.launches)
    }

    @Test(timeout = 60_000) fun networkComingBackShortensPause() = runBlocking {
        browser.result = { BrowserRefresh.Failed("page_not_opened") }
        repeat(10) { keeper.tick(); now += MIN } // попытки на 0, 1, 3 и 8 минуте; следующая только на 23
        assertEquals(4, browser.launches)
        assertFalse("после стольких неудач судили бы как обычно", keeper.cookiesExpired())
        keeper.networkRestored()
        assertEquals("пауза не выжидается", 5, browser.launches)
        assertTrue("неудачи без сети не в счёт: вход не приговорён", keeper.cookiesExpired())
        now += MIN
        keeper.tick()
        assertEquals("паузы начались заново с минуты", 6, browser.launches)
    }

    @Test(timeout = 60_000) fun profileStopsOwningCookiesAfterThreeRefusals() = runBlocking {
        assertTrue(keeper.ownsCookies())
        browser.result = { BrowserRefresh.SignedOut }
        repeat(100) { keeper.tick(); now += MIN }
        assertFalse(keeper.ownsCookies())
        assertTrue(keeper.hasProfile())
        browser.pending = true
        keeper.adopt()
        assertTrue(keeper.ownsCookies())
    }

    @Test(timeout = 60_000) fun leavingLoginScreenDoesNotDropTheNewProfile() = runBlocking {
        val completing = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        browser.profile = false
        browser.pending = true
        keeper.beginLogin()
        val screen = launch(Dispatchers.Default) {
            try { keeper.acceptLogin(fromBrowser = true) { completing.complete(Unit); finish.await() } }
            finally { withContext(NonCancellable) { keeper.discardPending() } }
        }
        completing.await()
        screen.cancel()
        finish.complete(Unit)
        screen.join()
        assertTrue(browser.profile)
        assertEquals(0, browser.discarded)
    }

    // ───────── ожидание свежих cookie перед запросами ─────────

    @Test(timeout = 60_000) fun requestsWaitForRefreshWhenScheduleWasMissed() = runBlocking {
        browser.last = now - 4 * 60 * MIN
        browser.expires = browser.last!! + 10 * MIN
        val gate = CompletableDeferred<Unit>()
        browser.result = { gate.await(); BrowserRefresh.Cookies("SAPISID=$SECRET", now + 10 * MIN) }
        assertTrue(keeper.cookiesExpired())
        val waiting = List(3) { async(Dispatchers.Default) { keeper.awaitFresh() } }
        delay(200)
        assertTrue("запросы ждут обновления", waiting.none { it.isCompleted })
        gate.complete(Unit)
        withTimeout(5_000) { waiting.forEach { it.await() } }
        assertEquals(1, browser.launches)
        assertEquals("к возврату cookie уже применены", 1, applied.size)
        assertFalse(keeper.cookiesExpired())
    }

    @Test(timeout = 60_000) fun requestsDoNotWaitWhileScheduleIsKept() = runBlocking {
        browser.last = now - 5 * MIN
        browser.expires = now + 5 * MIN
        keeper.awaitFresh()
        assertFalse(keeper.cookiesExpired())
        // PSIDRTS уже истёк, но расписание не пропущено: такой сервер принимает, ждать нечего
        now += 7 * MIN
        keeper.awaitFresh()
        assertTrue("гостевой ответ в это время ещё не приговор", keeper.cookiesExpired())
        now += 9 * MIN // обновление по расписанию идёт прямо сейчас
        keeper.awaitFresh()
        assertEquals(0, browser.launches)
    }

    @Test(timeout = 60_000) fun hungBrowserIsNotWaitedBeyondLimit() = runBlocking {
        val impatient = SessionKeeper(browser, scope, { logs += it }, clock = { now }, waitLimitMs = 300)
        impatient.attach(SessionKeeper.Target({ applied += it; CookieRefresh.APPLIED }, { true }, { true }))
        val gate = CompletableDeferred<Unit>()
        browser.result = { gate.await(); BrowserRefresh.Cookies("SAPISID=$SECRET", now + 10 * MIN) }
        withTimeout(5_000) { impatient.awaitFresh() }
        assertTrue(impatient.cookiesExpired())
        val t = System.nanoTime()
        impatient.awaitFresh()
        assertFalse(impatient.revive())
        assertTrue("потолок один на запуск, а не на каждый запрос", System.nanoTime() - t < 200_000_000L)
        assertTrue(applied.isEmpty())
        gate.complete(Unit)
        withTimeout(5_000) { while (browser.last == null) delay(10) }
        assertEquals("запуск не прерван ожиданием", 1, applied.size)
        assertEquals(1, browser.launches)
    }

    @Test(timeout = 60_000) fun failedRefreshNeitherBlocksNorCondemnsSession() = runBlocking {
        browser.result = { BrowserRefresh.Failed("page_not_opened") }
        withTimeout(5_000) { keeper.awaitFresh() }
        assertTrue(keeper.cookiesExpired())
        withTimeout(1_000) { keeper.awaitFresh() } // пауза после неудачи: без нового запуска
        assertEquals(1, browser.launches)
        repeat(100) { keeper.tick(); now += MIN }
        assertFalse("после нескольких неудач судим как обычно", keeper.cookiesExpired())
    }

    @Test(timeout = 60_000) fun browserThatSaysSignedOutEndsTheBenefitOfDoubt() = runBlocking {
        browser.result = { BrowserRefresh.SignedOut }
        withTimeout(5_000) { keeper.awaitFresh() }
        assertFalse(keeper.cookiesExpired())
    }

    // ───────── cookie отдаются до закрытия браузера ─────────

    private fun cookies(value: String) = BrowserRefresh.Cookies("SAPISID=$value", now + 10 * MIN)

    @Test(timeout = 60_000) fun replacedCookiesReleaseRequestsWhileBrowserStillRuns() = runBlocking {
        val close = CompletableDeferred<Unit>()
        browser.early = cookies("early")
        browser.result = { close.await(); cookies("late") }
        withTimeout(5_000) { keeper.awaitFresh() }
        assertEquals(listOf("SAPISID=early"), applied.toList())
        assertFalse(keeper.cookiesExpired())
        assertTrue("пока браузер дорабатывает, нового запуска нет", withTimeout(5_000) { keeper.revive() })
        close.complete(Unit)
        withTimeout(5_000) { while (applied.size < 2) delay(10) }
        assertEquals("перед закрытием прочитано другое — применено", "SAPISID=late", applied.last())
        assertEquals(1, browser.launches)
    }

    @Test(timeout = 60_000) fun unchangedCookiesAreNotAppliedTwice() = runBlocking {
        browser.early = cookies("same")
        browser.result = { cookies("same") }
        keeper.tick()
        delay(200)
        assertEquals(listOf("SAPISID=same"), applied.toList())
    }

    @Test(timeout = 60_000) fun failedSecondReadDoesNotUndoTheFirst() = runBlocking {
        browser.early = cookies("early")
        val second: List<suspend () -> BrowserRefresh> = listOf(
            { BrowserRefresh.Failed("page_timeout") },
            { BrowserRefresh.SignedOut },
            { error("браузер упал") },
            { answer = CookieRefresh.REJECTED; cookies("late") },
        )
        for (read in second) {
            answer = CookieRefresh.APPLIED
            val close = CompletableDeferred<Unit>()
            browser.result = { close.await(); read() }
            assertTrue(withTimeout(5_000) { keeper.revive() })
            val marked = browser.last
            close.complete(Unit)
            withTimeout(5_000) { while (logs.none { "прочитанные раньше" in it }) delay(10) }
            logs.clear()
            assertEquals(marked, browser.last)
            assertTrue(keeper.ownsCookies())
            assertTrue("неудачей запуск не считается", keeper.revive())
            now += 30 * MIN
        }
        assertEquals(List(4) { "SAPISID=early" }, applied.toList())
    }

    @Test(timeout = 60_000) fun earlyCookiesThatCouldNotBeCheckedLeaveTheFinalReadInCharge() = runBlocking {
        val answers = ArrayDeque(listOf(CookieRefresh.FAILED, CookieRefresh.APPLIED))
        val k = SessionKeeper(browser, scope, { logs += it }, clock = { now })
        k.attach(SessionKeeper.Target({ c -> answers.removeFirst().also { if (it == CookieRefresh.APPLIED) applied += c } }, { true }, { true }))
        browser.early = cookies("early")
        browser.result = { cookies("early") }
        assertTrue(withTimeout(5_000) { k.revive() })
        assertEquals(listOf("SAPISID=early"), applied.toList())
        assertEquals(now, browser.last)
    }

    // ───────── перерыв 10–22 минуты ─────────

    @Test(timeout = 60_000) fun cookiesExpiredAtStartAreRefreshedWithoutWaitingForSchedule() = runBlocking {
        browser.last = now - 12 * MIN
        browser.expires = now - 2 * MIN
        val gate = CompletableDeferred<Unit>()
        browser.result = { gate.await(); cookies("new") }
        val waiting = async(Dispatchers.Default) { keeper.awaitFresh() }
        delay(200)
        assertFalse("запрос ждёт", waiting.isCompleted)
        gate.complete(Unit)
        assertTrue(withTimeout(5_000) { waiting.await() })
        assertEquals(1, browser.launches)
        // дальше, пока Lyra открыта, истёкший PSIDRTS запросы снова не держит
        now += 12 * MIN
        keeper.tick()
        assertTrue(keeper.awaitFresh())
        assertEquals(1, browser.launches)
    }

    @Test(timeout = 60_000) fun scheduleStepAlsoStartsWithCookiesExpiredAtStart() = runBlocking {
        browser.last = now - 12 * MIN
        browser.expires = now - 2 * MIN
        keeper.tick()
        assertEquals(1, browser.launches)
    }

    @Test(timeout = 60_000) fun startRefreshHasTheSameWaitLimit() = runBlocking {
        browser.last = now - 12 * MIN
        browser.expires = now - 2 * MIN
        val impatient = SessionKeeper(browser, scope, { logs += it }, clock = { now }, waitLimitMs = 300)
        impatient.attach(SessionKeeper.Target({ CookieRefresh.APPLIED }, { true }, { true }))
        browser.result = { delay(60_000); cookies("new") }
        assertFalse(withTimeout(5_000) { impatient.awaitFresh() })
        impatient.close(100)
    }

    @Test(timeout = 60_000) fun freshnessForJournal() = runBlocking {
        browser.result = { BrowserRefresh.Cookies("SAPISID=$SECRET", now + 10 * MIN) }
        keeper.tick()
        now += 12 * MIN
        assertEquals("cookie из профиля обновлялись 12 мин назад; PSIDRTS истёк 120 с назад", keeper.freshness())
        browser.profile = false
        assertEquals(null, keeper.freshness())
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
