package com.volna.music.player

import com.volna.music.data.stats.ListenOutcome
import com.volna.music.data.stats.ListenSink
import com.volna.music.data.stats.ListenSnapshot
import com.volna.music.data.stats.PlayTimeMeter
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
 *  - [paused] — аудио остановилось (пауза, буферизация, перемотка): счётчик звучания замирает, [playing] его возобновляет;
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
    /** Локальная статистика: каждое прослушивание (по реально проигранному времени) уходит сюда. Не зависит от сети и YouTube. */
    private val listens: ListenSink? = null,
    /** Монотонные часы, мс (для подсчёта звучания). */
    clock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val wallClock: () -> Long = System::currentTimeMillis,
    /** Играет ли текущий трек из скачанного файла/без сети (читается при записи). */
    private val offline: () -> Boolean = { false },
    private val checkpointEveryMs: Long = 20_000L,
) {
    private val meter = PlayTimeMeter(clock)
    private var listenId = ""
    private var listenStartedAt = 0L
    private var lastCheckpointMs = 0L
    private var listenOffline = false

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
        meter.reset()
        listenId = java.util.UUID.randomUUID().toString()
        lastCheckpointMs = 0L
    }

    /** Те же данные трека стали точнее (настоящая длина, нашёлся артист): прослушивание продолжается. */
    fun update(track: Track) {
        if (this.track?.videoId == track.videoId) this.track = track
    }

    /** Аудио остановилось (пауза/буферизация/перемотка): время звучания не копится. */
    fun paused() {
        meter.pause()
        checkpoint()
    }

    /** Чекпоинт после паузы/остановки: хвост до 20 с не теряется, если процесс убьют. */
    private fun checkpoint() {
        val t = track ?: return
        if (!started || listens == null) return
        val total = meter.totalMs()
        if (total - lastCheckpointMs < MIN_CHECKPOINT_DELTA_MS) return
        lastCheckpointMs = total
        listens.checkpoint(snapshot(t, source, total, t.durationMs ?: 0L))
    }

    /**
     * Сервис остановлен посреди трека: корректный финал без ложного «пропуска» — статистика получает INTERRUPTED
     * (или COMPLETED, если уже ≥ [completedFraction]). События шины и отчёт в историю не шлём.
     */
    fun interrupted(positionMs: Long, durationMs: Long) {
        val t = track ?: return
        val wasStarted = started
        track = null
        started = false
        if (!wasStarted) return
        val duration = durationMs.takeIf { it > 0 } ?: t.durationMs ?: 0L
        meter.pause()
        val outcome = if (duration > 0 && positionMs >= duration * completedFraction) ListenOutcome.COMPLETED else ListenOutcome.INTERRUPTED
        listens?.finish(snapshot(t, source, meter.totalMs(), duration), outcome)
        meter.reset()
    }

    private var lastFinished: Pair<ListenSnapshot, ListenOutcome>? = null

    /** Кроссфейд: призрак реально проиграл [ms] хвоста только что завершённого (ENDED) трека — добавляем к его прослушиванию. */
    fun addTail(ms: Long) {
        val (snap, outcome) = lastFinished ?: return
        if (listens == null || ms < MIN_TAIL_MS) return
        val updated = snap.copy(playedMs = snap.playedMs + minOf(ms, MAX_TAIL_MS))
        lastFinished = updated to outcome
        listens.finish(updated, outcome)
    }

    fun playing() {
        val t = track ?: return
        meter.resume()
        if (started) return
        started = true
        listenStartedAt = wallClock()
        listenOffline = offline()
        bus.emit(PlaybackEvent.Started(t, source))
        report { reportStart(t.videoId) }
    }

    fun progress(positionMs: Long) {
        val t = track ?: return
        if (!started) return
        if (listens != null && meter.totalMs() - lastCheckpointMs >= checkpointEveryMs) {
            lastCheckpointMs = meter.totalMs()
            listens.checkpoint(snapshot(t, source, meter.totalMs(), t.durationMs ?: 0L))
        }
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
        // Статистика: реально звучавшее время. Хвост кроссфейда, доигранный призраком, добавляет [addTail] по факту.
        if (listens != null) {
            meter.pause()
            val outcome = if (completed || kind == LeaveKind.ENDED) ListenOutcome.COMPLETED else ListenOutcome.SKIPPED
            val snap = snapshot(t, src, meter.totalMs(), duration)
            lastFinished = snap to outcome
            listens.finish(snap, outcome)
        }
        meter.reset()
        when {
            completed -> bus.emit(PlaybackEvent.Completed(t, src, playedMs))
            kind == LeaveKind.SKIPPED -> bus.emit(PlaybackEvent.Skipped(t, src, positionMs, duration))
        }
        report { reportEnd(t.videoId, playedMs) }
    }

    private fun snapshot(t: Track, src: QueueSource?, playedMs: Long, durationMs: Long) =
        ListenSnapshot(listenId, t, src, listenStartedAt, playedMs, durationMs, listenOffline)

    private companion object {
        /** Хвост короче минимального кроссфейда (500 мс) — погрешность позиции при обычном переходе, не кроссфейд. */
        const val MIN_TAIL_MS = 500L
        const val MIN_CHECKPOINT_DELTA_MS = 1_000L
        /** Не длиннее максимального кроссфейда (12 с): защита от ложного «хвоста». */
        const val MAX_TAIL_MS = 12_500L
    }

    private fun report(block: suspend PlaybackReporter.() -> Unit) {
        val r = reporter ?: return
        scope.launch {
            if (!sendHistory()) return@launch
            com.volna.music.util.runCatchingCancellable { r.block() }
        }
    }
}
