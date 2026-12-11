package com.volna.music.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Состояние таймера сна для UI. */
sealed interface SleepTimerState {
    data object Off : SleepTimerState
    /** Остановить через [remainingMs] (обновляется раз в секунду). */
    data class Countdown(val remainingMs: Long, val totalMs: Long) : SleepTimerState
    /** Остановить после окончания текущего трека. */
    data object EndOfTrack : SleepTimerState
}

/**
 * Таймер сна. Публичный API для UI: [state], [start], [startEndOfTrack], [extend], [cancel].
 * Когда таймер срабатывает, плеер ставится на паузу (подписка в PlayerControllerImpl через [fired]).
 */
class SleepTimer(
    private val scope: CoroutineScope,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val tickMs: Long = 1_000L,
) {
    private val _state = MutableStateFlow<SleepTimerState>(SleepTimerState.Off)
    val state: StateFlow<SleepTimerState> = _state.asStateFlow()

    private val _fired = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** Сигнал «пора остановить воспроизведение». */
    val fired: SharedFlow<Unit> = _fired.asSharedFlow()

    private var job: Job? = null
    private var endAtMs = 0L
    private var totalMs = 0L

    fun start(minutes: Int) = start(minutes * 60_000L)

    fun start(durationMs: Long) {
        require(durationMs > 0) { "durationMs <= 0" }
        job?.cancel()
        totalMs = durationMs
        endAtMs = nowMs() + durationMs
        _state.value = SleepTimerState.Countdown(durationMs, durationMs)
        job = scope.launch {
            while (true) {
                val left = endAtMs - nowMs()
                if (left <= 0) break
                _state.value = SleepTimerState.Countdown(left, totalMs)
                delay(minOf(tickMs, left))
            }
            _state.value = SleepTimerState.Off
            _fired.tryEmit(Unit)
        }
    }

    fun startEndOfTrack() {
        job?.cancel()
        job = null
        _state.value = SleepTimerState.EndOfTrack
    }

    /** Добавить время к активному обратному отсчёту. */
    fun extend(minutes: Int) {
        val s = _state.value as? SleepTimerState.Countdown ?: return
        val add = minutes * 60_000L
        endAtMs += add
        totalMs += add
        _state.value = s.copy(remainingMs = s.remainingMs + add, totalMs = totalMs)
    }

    fun cancel() {
        job?.cancel()
        job = null
        _state.value = SleepTimerState.Off
    }

    /** Вызывает плеер, когда трек доигран. @return true — таймер «до конца трека» сработал и плеер нужно остановить. */
    fun onTrackEnded(): Boolean {
        if (_state.value != SleepTimerState.EndOfTrack) return false
        _state.value = SleepTimerState.Off
        return true
    }
}
