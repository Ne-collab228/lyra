package com.volna.music.player

import com.volna.music.domain.PlaybackEvent
import com.volna.music.domain.PlaybackEventBus
import com.volna.music.domain.PlaybackReporter
import com.volna.music.domain.QueueSource
import com.volna.music.domain.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Как закончилось прослушивание трека. */
enum class LeaveKind {
    /** Доиграл до конца (авто-переход, конец очереди). */
    ENDED,
    /** Пользователь переключил/сменил очередь. */
    SKIPPED,
    /** «Назад», удаление из очереди и т.п. — негативного сигнала нет, но ≥90% всё равно считается дослушанным. */
    SILENT,
}

/**
 * Превращает жизненный цикл трека в события шины (Started/Completed/Skipped) и отчёты в историю YouTube.
 * Без зависимостей от Android: время и отправка — через параметры.
 *
 * Контракт:
 *  - [trackSelected] — трек стал текущим (воспроизведение ещё может не идти);
 *  - [playing] — аудио реально пошло: один раз на выбор трека выдаёт Started и reportStart;
 *  - [progress] — периодически (отчёт в историю раз в [progressIntervalMs] позиции воспроизведения);
 *  - [left] — трек перестал быть текущим. Идемпотентен: повторный вызов без нового [trackSelected] ничего не делает.
 *    Трек, который так и не начал играть, событий не порождает.
 */
class PlaybackTracker(
    private val bus: PlaybackEventBus,
    private val reporter: PlaybackReporter?,
    private val sendHistory: suspend () -> Boolean,
    private val scope: CoroutineScope,
    private val progressIntervalMs: Long = 30_000L,
    private val completedFraction: Double = 0.9,
) {
    private var track: Track? = null
    private var source: QueueSource? = null
    private var started = false
    private var lastReportedPosition = 0L

    val currentTrack: Track? get() = track

    fun trackSelected(track: Track, source: QueueSource?) {
        this.track = track
        this.source = source
        started = false
        lastReportedPosition = 0L
    }

    fun playing() {
        val t = track ?: return
        if (started) return
        started = true
        bus.emit(PlaybackEvent.Started(t, source))
        report { reportStart(t.videoId) }
    }

    fun progress(positionMs: Long) {
        val t = track ?: return
        if (!started) return
        if (positionMs - lastReportedPosition >= progressIntervalMs) {
            lastReportedPosition = positionMs
            report { reportProgress(t.videoId, positionMs) }
        }
    }

    fun left(kind: LeaveKind, positionMs: Long, durationMs: Long) {
        val t = track ?: return
        val wasStarted = started
        val src = source
        track = null
        started = false
        if (!wasStarted) return
        val duration = durationMs.takeIf { it > 0 } ?: t.durationMs ?: 0L
        val completed = kind == LeaveKind.ENDED ||
            (duration > 0 && positionMs >= duration * completedFraction)
        val playedMs = if (kind == LeaveKind.ENDED && duration > 0) maxOf(positionMs, duration) else positionMs
        when {
            completed -> bus.emit(PlaybackEvent.Completed(t, src, playedMs))
            kind == LeaveKind.SKIPPED -> bus.emit(PlaybackEvent.Skipped(t, src, positionMs, duration))
        }
        report { reportEnd(t.videoId, playedMs) }
    }

    private fun report(block: suspend PlaybackReporter.() -> Unit) {
        val r = reporter ?: return
        scope.launch {
            if (!sendHistory()) return@launch
            com.volna.music.util.runCatchingCancellable { r.block() }
        }
    }
}
