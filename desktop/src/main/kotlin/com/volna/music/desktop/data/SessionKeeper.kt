package com.volna.music.desktop.data

import com.volna.music.data.auth.CookieRefresh
import com.volna.music.data.auth.SessionBrowser
import com.volna.music.desktop.platform.BrowserRefresh
import com.volna.music.desktop.platform.KeptBrowser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.CoroutineContext

/**
 * Удержание входа: когда открывать скрытый профиль браузера и что делать с результатом.
 *
 * Обновление: при запуске, если прошлое старше [intervalMs] или короткие cookie уже просрочены; каждые [intervalMs], пока Lyra открыта (в том числе
 * сразу после сна ПК: сравниваются часы, а не таймер); по подозрению на потерю входа ([revive]); пока вход числится
 * потерянным — сразу, с теми же паузами.
 * Одновременно не больше одного запуска; после неудач пауза растёт; после [GIVE_UP_AFTER] ответов «не вошёл»
 * подряд попытки прекращаются до нового входа или перезапуска Lyra.
 */
class SessionKeeper(
    private val browser: KeptBrowser,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val intervalMs: Long = REFRESH_INTERVAL_MS,
    /** Потолок ожидания одного запуска браузера теми, кому нужны cookie: дальше запросы идут без них. */
    private val waitLimitMs: Long = WAIT_LIMIT_MS,
) : SessionBrowser {

    /** Куда отдавать cookie: репозиторий входа. */
    class Target(
        val apply: suspend (String) -> CookieRefresh,
        /** Есть вход, который стоит поддерживать (в том числе признанный потерянным). */
        val hasKeptSession: suspend () -> Boolean,
        /** false только если сохранённого входа нет вовсе: тогда профиль браузера никому не нужен. */
        val hasSavedSession: suspend () -> Boolean,
        /** Вход признан потерянным: восстанавливать сразу, не дожидаясь расписания. */
        val sessionExpired: () -> Boolean = { false },
    )

    private val target = CompletableDeferred<Target>()
    private val lock = Any()
    private var current: Run? = null
    /** PSIDRTS был просрочен уже при запуске Lyra и ещё не обновлён: расписания не ждём. null — ещё не смотрели. */
    private var staleAtStart: Boolean? = null
    /** Идёт вход, выход или закрытие: новые запуски запрещены. */
    private var holds = 0
    private var closed = false
    private var failures = 0
    private var signedOut = 0
    private var nextAllowedAt = 0L
    private var lastAttemptAt = 0L
    private var lastTickAt = 0L
    private var loop: Job? = null

    fun attach(t: Target) { target.complete(t) }

    private var online: Job? = null

    fun start(network: Flow<Boolean> = emptyFlow()) {
        online = scope.launch {
            var was = true
            network.collect { now ->
                if (now && !was) networkRestored()
                was = now
            }
        }
        loop = scope.launch {
            val t = target.await()
            // выход оборвался или файл сессии удалён: профиль с входом не должен оставаться на диске
            if (browser.hasProfile() && !t.hasSavedSession()) browser.forget()
            while (true) {
                try { tick() } catch (e: CancellationException) { throw e } catch (e: Exception) { log("удержание входа: ${e.javaClass.simpleName}") }
                delay(TICK_MS)
            }
        }
    }

    private class Run {
        /** Готовы ли cookie: true — уже применены, браузер при этом может ещё дорабатывать. */
        val ready = CompletableDeferred<Boolean>()
        lateinit var job: Deferred<Boolean>
        /** Итог подведён: следующее обращение начинает новый запуск. */
        @Volatile var over = false
        val startedNanos = System.nanoTime()

        /** Запуск отменяется: ждущих отпускаем сразу. */
        fun cancel() {
            ready.complete(false)
            job.cancel()
        }
    }

    /** Один шаг расписания. */
    suspend fun tick() {
        val now = clock()
        synchronized(lock) {
            // долгий разрыв между шагами — ПК спал: прежние паузы после неудач не действуют
            if (lastTickAt != 0L && now - lastTickAt > TICK_MS * 4) { failures = 0; nextAllowedAt = 0 }
            lastTickAt = now
        }
        val stale = staleAtStart()
        val t = target.await()
        if (!browser.hasProfile() || !t.hasKeptSession()) return
        if (t.sessionExpired()) { refresh("вход потерян"); return }
        if (due(now, intervalMs)) refresh("по расписанию") else if (stale) refresh("cookie просрочены при запуске")
    }

    private fun staleAtStart(): Boolean = synchronized(lock) {
        staleAtStart ?: (browser.hasProfile() && browser.cookieExpiresAt()?.let { clock() >= it } == true).also { staleAtStart = it }
    }

    /**
     * Сеть вернулась: неудачи без неё ничего не говорят о входе, счёт и паузы начинаются заново, как после сна.
     * Отказы «не вошёл» не забываются.
     */
    suspend fun networkRestored() {
        synchronized(lock) { if (failures > 0) { failures = 0; nextAllowedAt = 0 } }
        tick()
    }

    fun hasProfile(): Boolean = browser.hasProfile()

    /** Вход принят приложением (вход не через браузер удаляет прежний профиль). Уход с экрана это не прерывает. */
    suspend fun acceptLogin(fromBrowser: Boolean, complete: suspend () -> Unit) {
        withContext(Dispatchers.IO + NonCancellable) {
            complete()
            if (fromBrowser) adopt() else forget()
        }
    }

    override fun freshness(): String? {
        if (!browser.hasProfile()) return null
        val now = clock()
        val age = browser.lastRefreshAt()?.let { "cookie из профиля обновлялись ${(now - it) / 60_000} мин назад" } ?: "давность обновления неизвестна"
        val term = browser.cookieExpiresAt()?.let {
            val s = (now - it) / 1_000
            if (s >= 0) "PSIDRTS истёк $s с назад" else "PSIDRTS истекает через ${-s} с"
        } ?: "срок PSIDRTS неизвестен"
        return "$age; $term"
    }

    /** После трёх отказов профиль не считается хозяином cookie: снова принимаются значения из ответов. */
    override fun ownsCookies(): Boolean = browser.hasProfile() && synchronized(lock) { signedOut < GIVE_UP_AFTER }

    override suspend fun revive(): Boolean = refresh("вход под вопросом", waitLimitMs)

    override fun cookiesExpired(): Boolean {
        if (!browser.hasProfile() || synchronized(lock) { signedOut > 0 || failures >= GIVE_UP_AFTER }) return false
        val now = clock()
        return browser.cookieExpiresAt()?.let { now >= it } ?: due(now, intervalMs + OVERDUE_GRACE_MS)
    }

    /**
     * Ждём при запуске с просроченными cookie и когда расписание явно пропущено (ПК спал). Пока Lyra открыта, они
     * обновляются вовремя, а просроченный на несколько минут PSIDRTS сервер принимает (см. [REFRESH_INTERVAL_MS]).
     */
    override suspend fun awaitFresh(): Boolean {
        val stale = staleAtStart()
        if (!(stale || due(clock(), intervalMs + OVERDUE_GRACE_MS)) || !cookiesExpired()) return true
        return refresh("cookie просрочены", waitLimitMs)
    }

    private fun due(now: Long, after: Long): Boolean {
        val last = browser.lastRefreshAt() ?: return true
        return now - last >= after || now < last
    }

    /**
     * true — свежие cookie применены; браузер после этого может ещё дорабатывать, его не ждём.
     * [limitMs] — сколько от начала запуска ждать; сам запуск при этом не прерывается.
     */
    private suspend fun refresh(why: String, limitMs: Long? = null): Boolean {
        val run = synchronized(lock) {
            if (closed || holds > 0 || !browser.hasProfile()) return false
            current?.takeIf { !it.over && !it.job.isCompleted } ?: run {
                val now = clock()
                if (now < lastAttemptAt) nextAllowedAt = 0 // часы перевели назад
                if (signedOut >= GIVE_UP_AFTER) return false
                // слишком рано: true, если последняя попытка была успешной и cookie свежие
                if (now < nextAllowedAt) return failures == 0
                lastAttemptAt = now
                Run().also { r ->
                    r.job = scope.async(start = CoroutineStart.LAZY) { once(why, r) }
                    r.job.invokeOnCompletion { r.ready.complete(false) }
                    current = r
                }
            }
        }
        val left = limitMs?.let { it - (System.nanoTime() - run.startedNanos) / 1_000_000 }
        run.job.start()
        return if (left == null) run.ready.await() else withTimeoutOrNull(left) { run.ready.await() } ?: false
    }

    private class Applied(val problem: String?, val signedOut: Boolean = false)

    private suspend fun apply(t: Target, cookies: BrowserRefresh.Cookies): Applied = try {
        when (val r = t.apply(cookies.cookieHeader)) {
            CookieRefresh.APPLIED, CookieRefresh.NO_SESSION -> Applied(null)
            CookieRefresh.FOREIGN_ACCOUNT -> Applied("в профиле другой аккаунт, cookie не применены", signedOut = true)
            CookieRefresh.REJECTED -> Applied("сервер не принял cookie из профиля", signedOut = true)
            CookieRefresh.FAILED -> Applied("проверить cookie не удалось ($r)")
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Applied(e.javaClass.simpleName)
    }

    private suspend fun once(why: String, run: Run): Boolean {
        val t = target.await()
        log("обновляю вход из профиля браузера ($why)")
        val self = currentCoroutineContext()
        return coroutineScope {
            // cookie, отданные до закрытия браузера, применяются сразу: ждущие запросы не стоят, пока он дорабатывает
            var early: Pair<String, Deferred<Applied>>? = null
            val result = try {
                browser.refresh { fresh ->
                    if (early == null) early = fresh.cookieHeader to async {
                        apply(t, fresh).also {
                            if (it.problem == null) {
                                succeeded(self, fresh.shortLivedExpiresAt)
                                run.ready.complete(true)
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                BrowserRefresh.Failed(e.javaClass.simpleName)
            }
            val first = early
            val ok = if (first != null && first.second.await().problem == null) {
                readAgain(t, self, first.first, result)
                true
            } else {
                conclude(t, self, result)
            }
            run.over = true
            run.ready.complete(ok)
            ok
        }
    }

    /** Чтение перед закрытием браузера после уже принятого: может только обновить cookie, принятого не отменяет. */
    private suspend fun readAgain(t: Target, self: CoroutineContext, applied: String, result: BrowserRefresh) {
        if (result !is BrowserRefresh.Cookies) {
            val why = (result as? BrowserRefresh.Failed)?.reason ?: "страница не подтвердила вход"
            log("перед закрытием браузера cookie не прочитаны: $why; действуют прочитанные раньше")
            return
        }
        if (result.cookieHeader == applied) return
        val problem = apply(t, result).problem
        if (problem != null) return log("cookie, прочитанные перед закрытием, не применены: $problem; действуют прочитанные раньше")
        synchronized(lock) {
            self.ensureActive()
            browser.markRefreshed(clock(), result.shortLivedExpiresAt)
        }
    }

    /** Итог запуска, в котором cookie ещё не приняты. */
    private suspend fun conclude(t: Target, self: CoroutineContext, result: BrowserRefresh): Boolean {
        val outcome = when (result) {
            is BrowserRefresh.Cookies -> apply(t, result)
            BrowserRefresh.SignedOut -> Applied("в профиле браузера вход не действует", signedOut = true)
            is BrowserRefresh.Failed -> Applied(result.reason)
        }
        val problem = outcome.problem
        if (problem == null) {
            succeeded(self, (result as BrowserRefresh.Cookies).shortLivedExpiresAt)
            return true
        }
        synchronized(lock) {
            self.ensureActive() // запуск отменили (выход, вход): его итог не учитывается
            failures++
            if (outcome.signedOut) signedOut++
            val pause = BACKOFF_MS[minOf(failures, BACKOFF_MS.size) - 1]
            nextAllowedAt = clock() + pause
            log(
                "обновить вход не удалось: $problem; " +
                    if (signedOut >= GIVE_UP_AFTER) "больше не пробую до нового входа или перезапуска"
                    else "следующая попытка не раньше чем через ${pause / 60_000} мин",
            )
        }
        return false
    }

    private fun succeeded(self: CoroutineContext, expiresAt: Long?) {
        synchronized(lock) {
            self.ensureActive()
            val now = clock()
            failures = 0
            signedOut = 0
            staleAtStart = false
            nextAllowedAt = now + MIN_GAP_MS
            browser.markRefreshed(now, expiresAt)
            log("вход обновлён из профиля браузера")
        }
    }

    /**
     * На время входа: текущий запуск отменяется, новые не начинаются. Парный вызов — [endLogin].
     * Конца отменённого запуска не ждём: проверка cookie может висеть на сетевом запросе. Применить она уже ничего
     * не сможет, а удаление и смену профиля сам браузер выполняет после закрытия своего запуска.
     */
    fun beginLogin() {
        synchronized(lock) { holds++; current.also { current = null } }?.cancel()
    }

    fun endLogin() { synchronized(lock) { holds-- } }

    /** Вход через браузер принят приложением: его профиль становится основным. */
    suspend fun adopt() {
        if (!browser.adopt()) return
        synchronized(lock) { failures = 0; signedOut = 0; staleAtStart = false; nextAllowedAt = clock() + MIN_GAP_MS }
        browser.markRefreshed(clock(), null)
    }

    suspend fun discardPending() = browser.discardPending()

    /** Выход или вход другим способом: закрыть браузер и удалить профиль. */
    override suspend fun forget() {
        withContext(NonCancellable) {
            beginLogin()
            try {
                browser.forget()
                synchronized(lock) { failures = 0; signedOut = 0; staleAtStart = false; nextAllowedAt = 0 }
            } finally {
                endLogin()
            }
        }
    }

    /** Lyra закрывается. */
    fun close(budgetMs: Long) {
        val running = synchronized(lock) { closed = true; current }
        loop?.cancel()
        online?.cancel()
        // сначала вежливо закрыть браузер, потом отменять ожидание
        browser.stopNow(budgetMs)
        running?.cancel()
    }

    companion object {
        /**
         * Как часто открывать профиль. Проверено на Edge 159: через 21 минуту после входа скрытый Edge сам обновил
         * обе привязки, а вход действовал. Копия cookie у Lyra при этом не в опасности: 23.12 (0.1.2, без удержания)
         * вход сделан в 09:52, *PSIDRTS истёк около 10:02, а после перезапуска в 11:29 «Мне нравится» и коллекция
         * загрузились — сервер принимает просроченный *PSIDRTS не меньше 1 ч 37 мин. Поэтому расписание не привязано
         * к сроку cookie. Более редкий интервал обновления браузером не проверялся.
         */
        const val REFRESH_INTERVAL_MS = 20 * 60_000L
        const val TICK_MS = 30_000L
        /** Запас, после которого обновление по расписанию считается пропущенным (обычно оно опаздывает не больше чем на тик и сам запуск). */
        const val OVERDUE_GRACE_MS = 2 * 60_000L
        /** Обычный скрытый запуск занимает 5–10 с; дольше этого — зависание, данные не ждут. */
        const val WAIT_LIMIT_MS = 20_000L
        /** Не чаще одного запуска в минуту, в том числе по подозрению. */
        const val MIN_GAP_MS = 60_000L
        const val GIVE_UP_AFTER = 3
        val BACKOFF_MS = longArrayOf(60_000L, 2 * 60_000L, 5 * 60_000L, 15 * 60_000L, 30 * 60_000L)
    }
}
