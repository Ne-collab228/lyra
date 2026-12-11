package com.volna.music

import com.volna.music.di.AppScope
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.DownloadRepository
import com.volna.music.domain.SettingsRepository
import com.volna.music.domain.WaveEngine
import com.volna.music.ui.components.userMessage
import com.volna.music.ui.navigation.UiCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Ранняя инициализация и «сквозные» подписки, которым не принадлежит ни один экран.
 *
 * Hilt создаёт синглтоны лениво. [WaveEngine] подписывается на шину событий в init, а [DownloadRepository] —
 * на лайки (автоскачивание); если их никто не внедрил, ранние события теряются. Поэтому [start] вызывается
 * из `VolnaApp.onCreate` и «трогает» оба.
 */
@Singleton
class AppSession @Inject constructor(
    private val wave: WaveEngine,
    private val downloads: DownloadRepository,
    private val coordinator: UiCoordinator,
    private val auth: AuthRepository,
    private val settings: SettingsRepository,
    @AppScope private val scope: CoroutineScope,
) {
    private var started = false

    fun start() {
        if (started) return
        started = true
        // Обращение к полям создаёт синглтоны (и подписки в их init) уже сейчас.
        wave.state.value
        downloads.downloads.value
        coordinator.startSync()
        importAfterLogin()
    }

    /**
     * Вход выполнен уже после онбординга (Профиль → «Войти»): подтягиваем лайки и историю в волну.
     * Во время онбординга импорт предлагает сам экран онбординга.
     */
    private fun importAfterLogin() {
        scope.launch {
            auth.state.map { it is AuthState.LoggedIn }.distinctUntilChanged().drop(1).collect { loggedIn ->
                if (!loggedIn) coordinator.resetLikes()
                if (loggedIn && settings.settings.value.onboardingDone) {
                    scope.launch {
                        runCatching { wave.importFromAccount() }
                            .onSuccess { coordinator.message("Лайки и история из YouTube Music учтены в «Моей волне»") }
                            .onFailure { coordinator.message("Не удалось импортировать лайки: ${it.userMessage()}") }
                    }
                }
            }
        }
    }
}
