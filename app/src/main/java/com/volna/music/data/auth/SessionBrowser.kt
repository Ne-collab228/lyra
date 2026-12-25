package com.volna.music.data.auth

/**
 * Браузер, который держит сессию живой вместо приложения (Windows: сохранённый профиль Edge). Google привязывает
 * сессию к браузеру, где выполнен вход, и обновить такие cookie может только он. На Android не используется.
 */
interface SessionBrowser {
    /** Есть рабочий сохранённый профиль: привязанные cookie берутся только из него. */
    fun ownsCookies(): Boolean

    /**
     * Обновить cookie из профиля (через [AuthRepositoryImpl.applyBrowserCookies]). true — свежие cookie применены
     * сейчас или только что. Параллельные вызовы ждут один и тот же запуск.
     */
    suspend fun revive(): Boolean

    /** Для журнала при гостевом ответе: давность обновления и срок короткой cookie, без значений. null — профиля нет. */
    fun freshness(): String? = null

    /**
     * Короткие cookie уже просрочены, а браузер ещё не говорил, что вход не действует: «гостевой» ответ сейчас
     * объясняется сроком cookie, а не потерей входа.
     */
    fun cookiesExpired(): Boolean = false

    /**
     * Перед запросом аккаунта: если cookie заведомо просрочены (Lyra была закрыта, ПК спал), дождаться их обновления,
     * но не дольше потолка. Иначе возвращается сразу. false — ждать было нужно, а свежих cookie так и нет.
     */
    suspend fun awaitFresh(): Boolean = true

    /** Выход из аккаунта: закрыть браузер и удалить профиль. */
    suspend fun forget()
}

/**
 * Сколько все запросы этой корутины вместе готовы ждать свежих cookie ([com.volna.music.domain.AuthRepository.awaitFreshCookies]).
 * Для потока музыки: у подбора адреса свой общий таймаут, и гостевые клиенты должны в него успеть.
 */
class CookieWaitLimit(ms: Long) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    private val until = System.nanoTime() + ms * 1_000_000
    val leftMs: Long get() = ((until - System.nanoTime()) / 1_000_000).coerceAtLeast(0)

    companion object Key : kotlin.coroutines.CoroutineContext.Key<CookieWaitLimit>
}

/** Что стало с cookie, прочитанными из профиля браузера. */
enum class CookieRefresh {
    APPLIED,
    /** Приложению нечего обновлять: гость, выход или вход сменился, пока шла проверка. */
    NO_SESSION,
    /** Другой аккаунт или канал: не применяются. */
    FOREIGN_ACCOUNT,
    /** Сервер не принял эти cookie. */
    REJECTED,
    /** Проверить не удалось (сеть, ограничение сервера). */
    FAILED,
}
