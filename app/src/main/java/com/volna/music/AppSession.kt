package com.volna.music

import com.volna.music.di.AppScope
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.DownloadRepository
import com.volna.music.domain.SettingsRepository
import com.volna.music.domain.WaveEngine
import com.volna.music.ui.navigation.AccountWatcher
import com.volna.music.ui.navigation.UiCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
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
    private val syncThrottle = SyncThrottle(SYNC_MIN_INTERVAL_MS)

    private var started = false

    fun start() {
        if (started) return
        started = true
        // Обращение к полям создаёт синглтоны (и подписки в их init) уже сейчас.
        wave.state.value
        downloads.downloads.value
        coordinator.startSync()
        AccountWatcher(auth, wave, settings, coordinator, scope).start()
        observeForeground()
    }

    /** Вход в приложение (холодный старт и возврат из фона): синхронизируемся с YouTube, не чаще раза в ~5 минут. */
    private fun observeForeground() {
        androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onStart(owner: androidx.lifecycle.LifecycleOwner) { syncOnForeground() }
        })
    }

    /** Фоновый импорт лайков/истории + обновление экранов. Тихо: ошибки не показываются (401/403 переведёт сессию в «истекла»). */
    internal fun syncOnForeground(now: Long = System.currentTimeMillis()): Boolean {
        if (!syncThrottle.tryAcquire(now)) return false
        scope.launch {
            auth.awaitRestored() // сохранённая сессия читается асинхронно
            if (auth.state.value !is AuthState.LoggedIn) { syncThrottle.release(); return@launch }
            // до завершения онбординга импорт предлагает сам онбординг (пользователь может отказаться)
            settings.loaded.first { it }
            if (!settings.settings.value.onboardingDone) { syncThrottle.release(); return@launch }
            val ok = runCatching { wave.importFromAccount() }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                .isSuccess
            if (ok) coordinator.requestRefresh() else syncThrottle.release()
        }
        return true
    }

}

private const val SYNC_MIN_INTERVAL_MS = 5 * 60_000L

/** Пропускает не чаще раза в [minIntervalMs]; [release] — откат после неудачи, чтобы повторить при следующем входе. */
class SyncThrottle(private val minIntervalMs: Long) {
    private var last: Long? = null
    private var previous: Long? = null

    @Synchronized
    fun tryAcquire(now: Long): Boolean {
        val l = last
        if (l != null && now - l in 0 until minIntervalMs) return false
        previous = l
        last = now
        return true
    }

    @Synchronized
    fun release() { last = previous }
}
