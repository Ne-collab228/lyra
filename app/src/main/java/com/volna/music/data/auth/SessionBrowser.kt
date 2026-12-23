package com.volna.music.data.auth

/**
 * Браузер, который держит сессию живой вместо приложения (Windows: сохранённый профиль Edge). Google привязывает
 * сессию к браузеру, где выполнен вход, и обновить такие cookie может только он. На Android не используется.
 */
interface SessionBrowser {
    /** Есть сохранённый профиль: привязанные cookie берутся только из него. */
    fun ownsCookies(): Boolean

    /**
     * Обновить cookie из профиля (через [AuthRepositoryImpl.applyBrowserCookies]). true — свежие cookie применены
     * сейчас или только что. Параллельные вызовы ждут один и тот же запуск.
     */
    suspend fun revive(): Boolean

    /** Выход из аккаунта: закрыть браузер и удалить профиль. */
    suspend fun forget()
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
