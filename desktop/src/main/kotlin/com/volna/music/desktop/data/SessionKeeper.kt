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
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Удержание входа: когда открывать скрытый профиль браузера и что делать с результатом.
 *
 * Обновление: при запуске, если прошлое старше [intervalMs]; каждые [intervalMs], пока Lyra открыта (в том числе
 * сразу после сна ПК: сравниваются часы, а не таймер); и по подозрению на потерю входа ([revive]).
 * Одновременно не больше одного запуска; после неудач пауза растёт; после [GIVE_UP_AFTER] ответов «не вошёл»
 * подряд попытки прекращаются до нового входа или перезапуска Lyra.
 */
class SessionKeeper(
    private val browser: KeptBrowser,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val intervalMs: Long = REFRESH_INTERVAL_MS,
) : SessionBrowser {

    /** Куда отдавать cookie: репозиторий входа. */
    class Target(
        val apply: suspend (String) -> CookieRefresh,
        /** Есть вход, который стоит поддерживать (в том числе признанный потерянным). */
        val hasKeptSession: suspend () -> Boolean,
        /** false только если сохранённого входа нет вовсе: тогда профиль браузера никому не нужен. */
        val hasSavedSession: suspend () -> Boolean,
    )

    private val target = CompletableDeferred<Target>()
    private val lock = Any()
    private var current: Deferred<Boolean>? = null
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

    fun start() {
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

    /** Один шаг расписания. */
    suspend fun tick() {
        val now = clock()
        synchronized(lock) {
            // долгий разрыв между шагами — ПК спал: прежние паузы после неудач не действуют
            if (lastTickAt != 0L && now - lastTickAt > TICK_MS * 4) { failures = 0; nextAllowedAt = 0 }
            lastTickAt = now
        }
        if (!browser.hasProfile() || !target.await().hasKeptSession()) return
        val last = browser.lastRefreshAt()
        if (last == null || now - last >= intervalMs || now < last) refresh("по расписанию")
    }

    override fun ownsCookies(): Boolean = browser.hasProfile()

    override suspend fun revive(): Boolean = refresh("вход под вопросом")

    private suspend fun refresh(why: String): Boolean {
        val run = synchronized(lock) {
            if (closed || holds > 0 || !browser.hasProfile()) return false
            current?.takeIf { !it.isCompleted } ?: run {
                val now = clock()
                if (now < lastAttemptAt) nextAllowedAt = 0 // часы перевели назад
                if (signedOut >= GIVE_UP_AFTER) return false
                // слишком рано: true, если последняя попытка была успешной и cookie свежие
                if (now < nextAllowedAt) return failures == 0
                lastAttemptAt = now
                scope.async(start = CoroutineStart.LAZY) { once(why) }.also { current = it }
            }
        }
        return try {
            run.await()
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive() // отменён запуск (выход, вход), а не ожидающий
            false
        }
    }

    private suspend fun once(why: String): Boolean {
        val t = target.await()
        log("обновляю вход из профиля браузера ($why)")
        var out = false
        val self = currentCoroutineContext()
        val problem: String? = try {
            when (val r = browser.refresh()) {
                is BrowserRefresh.Cookies -> when (val applied = t.apply(r.cookieHeader)) {
                    CookieRefresh.APPLIED, CookieRefresh.NO_SESSION -> null
                    CookieRefresh.FOREIGN_ACCOUNT -> { out = true; "в профиле другой аккаунт, cookie не применены" }
                    CookieRefresh.REJECTED -> { out = true; "сервер не принял cookie из профиля" }
                    CookieRefresh.FAILED -> "проверить cookie не удалось ($applied)"
                }
                BrowserRefresh.SignedOut -> { out = true; "в профиле браузера вход не действует" }
                is BrowserRefresh.Failed -> r.reason
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.javaClass.simpleName
        }
        synchronized(lock) {
            self.ensureActive() // запуск отменили (выход, вход): его итог не учитывается
            val now = clock()
            if (problem == null) {
                failures = 0
                signedOut = 0
                nextAllowedAt = now + MIN_GAP_MS
                browser.markRefreshed(now)
                log("вход обновлён из профиля браузера")
            } else {
                failures++
                if (out) signedOut++
                val pause = BACKOFF_MS[minOf(failures, BACKOFF_MS.size) - 1]
                nextAllowedAt = now + pause
                log(
                    "обновить вход не удалось: $problem; " +
                        if (signedOut >= GIVE_UP_AFTER) "больше не пробую до нового входа или перезапуска"
                        else "следующая попытка не раньше чем через ${pause / 60_000} мин",
                )
            }
        }
        return problem == null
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
        synchronized(lock) { failures = 0; signedOut = 0; nextAllowedAt = clock() + MIN_GAP_MS }
        browser.markRefreshed(clock())
    }

    suspend fun discardPending() = browser.discardPending()

    /** Выход или вход другим способом: закрыть браузер и удалить профиль. */
    override suspend fun forget() {
        withContext(NonCancellable) {
            beginLogin()
            try {
                browser.forget()
                synchronized(lock) { failures = 0; signedOut = 0; nextAllowedAt = 0 }
            } finally {
                endLogin()
            }
        }
    }

    /** Lyra закрывается. */
    fun close(budgetMs: Long) {
        val running = synchronized(lock) { closed = true; current }
        loop?.cancel()
        // сначала вежливо закрыть браузер, потом отменять ожидание
        browser.stopNow(budgetMs)
        running?.cancel()
    }

    companion object {
        /**
         * Как часто открывать профиль. Проверено на Edge 159: через 21 минуту после входа скрытый Edge сам обновил
         * обе привязки, а вход действовал. Более редкий интервал не проверялся.
         */
        const val REFRESH_INTERVAL_MS = 20 * 60_000L
        const val TICK_MS = 30_000L
        /** Не чаще одного запуска в минуту, в том числе по подозрению. */
        const val MIN_GAP_MS = 60_000L
        const val GIVE_UP_AFTER = 3
        val BACKOFF_MS = longArrayOf(60_000L, 2 * 60_000L, 5 * 60_000L, 15 * 60_000L, 30 * 60_000L)
    }
}
