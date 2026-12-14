package com.volna.music.data.stats

/**
 * Копит реально проигранное время трека. Часы — монотонные миллисекунды (в приложении SystemClock/nanoTime).
 * Считает только интервалы между [resume] и [pause]: пауза, буферизация и перемотка (плеер на время перемотки
 * уходит из isPlaying) не накручивают. Двойной [resume] и [pause] без [resume] безопасны.
 */
class PlayTimeMeter(private val now: () -> Long) {
    private var accumulated = 0L
    private var runningSince = -1L

    val isRunning: Boolean get() = runningSince >= 0

    fun resume() {
        if (runningSince < 0) runningSince = now()
    }

    fun pause() {
        if (runningSince >= 0) {
            accumulated += (now() - runningSince).coerceAtLeast(0)
            runningSince = -1L
        }
    }

    /** Проиграно на данный момент (включая текущий незавершённый интервал). */
    fun totalMs(): Long = accumulated + if (runningSince >= 0) (now() - runningSince).coerceAtLeast(0) else 0L

    fun reset() {
        accumulated = 0L
        runningSince = -1L
    }

    /** Добавить время, прозвучавшее вне основного плеера (хвост уходящего трека при кроссфейде). */
    fun add(ms: Long) {
        if (ms > 0) accumulated += ms
    }
}
