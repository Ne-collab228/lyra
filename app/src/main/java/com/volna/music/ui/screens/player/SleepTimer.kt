package com.volna.music.ui.screens.player

import com.volna.music.di.AppScope
import com.volna.music.domain.PlayerController
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Таймер сна. Интерфейс живёт в пакете UI: когда модуль player даст собственный API (например,
 * «остановить после текущего трека»), достаточно заменить реализацию.
 */
interface SleepTimer {
    /** Сколько осталось, мс; null — таймер выключен. */
    val remainingMs: StateFlow<Long?>
    fun start(minutes: Int)
    fun cancel()
}

/** Реализация на контракте PlayerController: по истечении ставит воспроизведение на паузу. */
@Singleton
class UiSleepTimer @Inject constructor(
    private val player: PlayerController,
    @AppScope private val scope: CoroutineScope,
) : SleepTimer {
    private val _remaining = MutableStateFlow<Long?>(null)
    override val remainingMs: StateFlow<Long?> = _remaining.asStateFlow()
    private var job: Job? = null

    override fun start(minutes: Int) {
        job?.cancel()
        _remaining.value = minutes * 60_000L
        job = scope.launch {
            val end = System.currentTimeMillis() + minutes * 60_000L
            while (true) {
                val left = end - System.currentTimeMillis()
                if (left <= 0) break
                _remaining.value = left
                delay(1000)
            }
            if (player.state.value.isPlaying) player.togglePlayPause()
            _remaining.value = null
        }
    }

    override fun cancel() {
        job?.cancel()
        _remaining.value = null
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class SleepTimerModule {
    @Binds abstract fun sleepTimer(impl: UiSleepTimer): SleepTimer
}
