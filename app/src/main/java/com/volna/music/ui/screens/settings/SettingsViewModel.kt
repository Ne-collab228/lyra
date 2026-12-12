package com.volna.music.ui.screens.settings

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.volna.music.domain.model.Account
import com.volna.music.domain.AppSettings
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.DownloadRepository
import com.volna.music.domain.SettingsRepository
import com.volna.music.domain.WaveEngine
import com.volna.music.ui.components.userMessage
import com.volna.music.ui.navigation.UiCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@Immutable
data class SettingsUi(
    val settings: AppSettings = AppSettings(),
    val auth: AuthState = AuthState.Guest,
    val usedBytes: Long = 0,
    /** null — список ещё не запрашивали. */
    val accounts: List<Account>? = null,
    /** Сессия Google истекла — предлагаем войти заново. */
    val sessionExpired: Boolean = false,
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settings: SettingsRepository,
    private val auth: AuthRepository,
    private val downloads: DownloadRepository,
    private val wave: WaveEngine,
    private val coordinator: UiCoordinator,
) : ViewModel() {

    private val extra = MutableStateFlow(Pair(0L, null as List<Account>?))

    val ui: StateFlow<SettingsUi> = combine(settings.settings, auth.state, extra, auth.sessionExpired) { s, a, (used, accounts), expired ->
        SettingsUi(s, a, used, accounts, expired)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUi(settings.settings.value))

    init {
        viewModelScope.launch { downloads.downloads.collect { refreshUsed() } }
    }

    private suspend fun refreshUsed() {
        val used = runCatching { downloads.usedBytes() }.getOrDefault(0)
        extra.update { it.copy(first = used) }
    }

    fun update(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch {
            try {
                settings.update(transform)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                coordinator.message("Не удалось сохранить настройки: ${e.userMessage()}")
            }
        }
    }

    fun logout() {
        viewModelScope.launch { runCatching { auth.logout() }.onFailure { coordinator.message(it.userMessage()) } }
    }

    fun loadAccounts() {
        viewModelScope.launch {
            val list = runCatching { auth.availableAccounts() }.getOrElse { coordinator.message(it.userMessage()); emptyList() }
            extra.update { it.copy(second = list) }
        }
    }

    fun dismissAccounts() { extra.update { it.copy(second = null) } }

    fun selectAccount(account: Account) {
        viewModelScope.launch {
            runCatching { auth.selectAccount(account) }
                .onSuccess { coordinator.message("Аккаунт: ${account.name}") }
                .onFailure { coordinator.message(it.userMessage()) }
        }
        dismissAccounts()
    }

    fun resetWave() {
        viewModelScope.launch {
            runCatching { wave.resetProfile() }
                .onSuccess { coordinator.message("Статистика волны сброшена") }
                .onFailure { coordinator.message(it.userMessage()) }
        }
    }

    fun clearDownloads() {
        viewModelScope.launch {
            val all = downloads.downloads.value.map { it.track.videoId }
            runCatching { downloads.remove(all) }
                .onSuccess { coordinator.message("Загрузки удалены") }
                .onFailure { coordinator.message("Не удалось удалить загрузки: ${it.userMessage()}") }
        }
    }
}
