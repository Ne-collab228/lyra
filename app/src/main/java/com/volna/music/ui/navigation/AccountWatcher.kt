package com.volna.music.ui.navigation

import com.volna.music.di.AppScope
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.SettingsRepository
import com.volna.music.domain.WaveEngine
import com.volna.music.ui.components.userMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** Сквозная реакция на аккаунт, общая для Android и Windows: потеря входа и новый вход. */
@Singleton
class AccountWatcher @Inject constructor(
    private val auth: AuthRepository,
    private val wave: WaveEngine,
    private val settings: SettingsRepository,
    private val coordinator: UiCoordinator,
    @AppScope private val scope: CoroutineScope,
) {
    private var started = false

    fun start() {
        if (started) return
        started = true
        watchSessionExpiry()
        watchAccountChanges()
        // запросы ушли раньше, чем обновились cookie (Windows): тихо перечитать главную и коллекцию
        scope.launch { auth.cookiesRecovered.collect { coordinator.requestRefresh() } }
    }

    /** Вход перестал действовать (401/403 или «гостевой» ответ): один раз предлагаем войти заново. */
    private fun watchSessionExpiry() {
        scope.launch {
            auth.sessionExpiredNotice.collect { expired ->
                if (expired) {
                    coordinator.resetLikes()
                    coordinator.message("Сессия Google истекла. Войдите в аккаунт снова", "Войти") {
                        coordinator.navigate(Route.Login)
                    }
                }
            }
        }
    }

    /**
     * Новый вход (в том числе поверх прежнего) или смена аккаунта уже после онбординга: волна забывает отказы
     * прежней сессии и подтягивает лайки и историю. Во время онбординга импорт предлагает сам экран онбординга.
     */
    private fun watchAccountChanges() {
        scope.launch {
            // восстановление сессии при старте — не «новый вход»: считаем переходы только после него
            auth.awaitRestored()
            auth.sessionChanges.distinctUntilChanged().drop(1).collect { key ->
                if (key == null) {
                    coordinator.resetLikes()
                    return@collect
                }
                wave.onAccountChanged()
                if (!settings.settings.value.onboardingDone) return@collect
                scope.launch {
                    runCatching { wave.importFromAccount() }
                        .onSuccess { coordinator.message("Лайки и история из YouTube Music учтены в «Моей волне»") }
                        .onFailure { coordinator.message("Не удалось импортировать лайки: ${it.userMessage()}") }
                }
            }
        }
    }
}
