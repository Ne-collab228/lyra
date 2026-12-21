package com.volna.music.player

import android.os.Looper
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.Clock
import androidx.media3.exoplayer.ExoPlayer

/** Что координатору нужно знать о следующем треке очереди (знает контроллер). */
internal data class NextTrackInfo(
    /** Скачан или поток разрешён: входящий заиграет быстро. */
    val ready: Boolean,
    /** Умный режим: тот же альбом — без перехода. */
    val blocked: Boolean,
    val durationMs: Long?,
)

/**
 * Оркестровка кроссфейда поверх основного плеера (входящий трек) и [GhostVoice] (уходящий хвост).
 * Вынесено из PlayerControllerImpl, чтобы проверять на настоящих ExoPlayer с FakeClock.
 * Все вызовы — на потоке [looper].
 */
internal class CrossfadeCoordinator(
    private val main: ExoPlayer,
    private val ghost: GhostVoice,
    private val clock: Clock,
    looper: Looper,
    private val seconds: () -> Int,
    private val nextTrack: (nextIndex: Int) -> NextTrackInfo?,
    /** Перейти к следующему треку основного плеера как к «дослушанному» (LeaveKind.ENDED в контроллере). */
    private val advanceMain: () -> Unit,
    private val warmAheadMs: Long = WARM_AHEAD_MS,
    /** Допуск на опоздание призрака: позже этого после расчётной точки старта — обычный переход в конце трека. */
    private val lateStartToleranceMs: Long = LATE_START_TOLERANCE_MS,
    /** Переход закончен/отменён: сколько мс хвоста уходящего трека реально прозвучало на призраке (для статистики). */
    private val onGhostTail: (Long) -> Unit = {},
    /** Позиция основного плеера; в тестах подменяется, чтобы воспроизвести «скачки» часов на реальном устройстве. */
    private val mainPosition: () -> Long = { main.currentPosition },
) {
    private val engine = CrossfadeEngine(ExoVoices(ghost, main))
    private val handler = clock.createHandler(looper, null)
    private var starting = false
    private var warmedFor: String? = null
    private var tailMs = 0L
    // Фаза 1 перехода: призрак запущен, основной ещё звучит с громкостью 1; ждём, пока призрак реально зазвучит.
    private var pending = false
    private var pendingFade = 0L
    private var pendingFrom = 0L
    private var pendingSince = 0L
    // Фаза 1б: призрак подтверждён, идёт короткий мини-переход (основной 1→0, призрак 0→1); -1 — ещё не начался.
    private var handoverStart = -1L
    // Трек, на котором кроссфейд отменён (расхождение/таймаут): до смены трека заново не пробуем.
    private var noCrossfadeFor: String? = null

    /** Переход идёт (ожидание входящего или затухание). */
    val isActive get() = engine.isActive

    /** Идёт собственный переход к следующему — слушатели плеера не должны считать его ручным. */
    val isStarting get() = starting

    /** Сколько раз сработал тик перехода (для тестов: на паузе тики не планируются). */
    internal var tickCount = 0
        private set

    private val fadeTick = object : Runnable {
        override fun run() {
            tickCount++
            // На паузе время перехода не идёт: тик не планируем, возобновит onPlayWhenReadyChanged(true).
            if (engine.tick(clock.elapsedRealtime(), incomingReady = main.playbackState == Player.STATE_READY)) {
                if (!engine.paused) handler.postDelayed(this, FADE_TICK_MS)
            } else {
                DiagLog.d(CF_TAG, "переход завершён: ${engine.endReason} (призрак pos=${ghost.positionMs}мс, основной pos=${mainPosition()}мс)")
                reportTail()
            }
        }
    }

    /** Вызывается тикером (~250 мс) во время воспроизведения. */
    fun maybeStart() {
        if (engine.isActive || pending) return
        if (noCrossfadeFor != null && noCrossfadeFor == main.currentMediaItem?.mediaId) return
        val sec = seconds()
        if (sec <= 0 || !main.isPlaying) return
        if (main.repeatMode == Player.REPEAT_MODE_ONE || main.pauseAtEndOfMediaItems) return
        val cur = main.currentMediaItemIndex
        val nextIdx = main.nextMediaItemIndex
        if (nextIdx == C.INDEX_UNSET || nextIdx == cur) return
        val next = nextTrack(nextIdx) ?: return
        if (next.blocked) return
        val dur = main.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return
        val fade = CrossfadePlanner.fadeMs(sec, dur, next.durationMs)
        if (fade <= 0 || !next.ready) return
        val item = main.currentMediaItem ?: return
        val startAt = dur - fade
        val pos = mainPosition()
        if (pos < startAt - warmAheadMs) return
        // ближе к концу даём основному плееру подгрузить начало следующего трека
        main.preloadConfiguration = ExoPlayer.PreloadConfiguration(warmAheadMs * 1000)
        if (warmedFor != item.mediaId) {
            warmedFor = item.mediaId
            DiagLog.d(CF_TAG, "прогрев призрака: ${item.mediaId}, старт перехода на ${startAt}мс из ${dur}мс, fade=${fade}мс")
        }
        ghost.warm(item, startAt)
        if (pos < startAt) return
        if (pos > startAt + lateStartToleranceMs || dur - pos < CrossfadePlanner.MIN_FADE_MS) {
            // Призрак не успел: НЕ стартуем с опозданием — обычный gapless в конце трека, хвост не теряется.
            DiagLog.w(CF_TAG, "призрак не готов к ${startAt}мс (pos=$pos, error=${ghost.error?.errorCodeName}) — обычный переход в конце трека")
            return
        }
        if (!ghost.isWarm(item.mediaId)) return // ждём готовности; пока позиция в допуске — повторим на следующем тике
        start(fade = minOf(fade, dur - pos), pos = pos)
    }

    private fun reportTail() {
        val played = minOf(engine.ghostPlayedMs, tailMs)
        tailMs = 0
        if (played > 0) onGhostTail(played)
    }

    /**
     * Фаза 1: запускаем призрак с упреждением и громкостью 0; основной НЕ трогаем — уходящий трек звучит без разрыва.
     * Когда призрак подтверждённо звучит (по своим часам) — мини-переход и [commit].
     */
    private fun start(fade: Long, pos: Long) {
        pendingFade = fade
        pendingSince = clock.elapsedRealtime()
        handoverStart = -1
        val target = pos + GHOST_LEAD_MS
        DiagLog.d(CF_TAG, "старт фазы 1: призрак с ${target}мс (громкость 0), основной пока звучит (pos=${pos}мс, fade=${fade}мс)")
        pending = true
        ghost.start(target, volume = 0f)
        handler.removeCallbacks(pendingTick)
        handler.postDelayed(pendingTick, PENDING_TICK_MS)
    }

    /** Фаза 1 не удалась: обычный gapless в конце трека, основной возвращается на полную громкость, причина — в журнал. */
    private fun abortPending(reason: String) {
        DiagLog.w(CF_TAG, "кроссфейд отменён в фазе 1 (${if (handoverStart >= 0) "мини-переход" else "ожидание призрака"}): $reason — обычный переход в конце трека")
        pending = false
        handoverStart = -1
        handler.removeCallbacks(pendingTick)
        noCrossfadeFor = main.currentMediaItem?.mediaId
        ghost.stop()
        warmedFor = null
        main.volume = 1f
    }

    private val pendingTick = object : Runnable {
        override fun run() {
            if (!pending) return
            val now = clock.elapsedRealtime()
            val mainPos = mainPosition()
            val left = main.duration - mainPos
            val ghostPos = ghost.positionMs
            when {
                ghost.error != null -> abortPending("ошибка призрака ${ghost.error?.errorCodeName}")
                left < 300 -> abortPending("до конца трека ${left}мс")
                handoverStart < 0 && now - pendingSince > PENDING_TIMEOUT_MS ->
                    abortPending("призрак не зазвучал за ${PENDING_TIMEOUT_MS}мс (pos=${ghostPos}мс)")
                handoverStart < 0 -> {
                    if (ghost.isAudible() && main.isPlaying) {
                        val diff = kotlin.math.abs(ghostPos - mainPos)
                        if (diff > MAX_HANDOVER_MISMATCH_MS) {
                            abortPending("расхождение призрака и основного ${diff}мс > ${MAX_HANDOVER_MISMATCH_MS}мс (призрак=${ghostPos}, основной=${mainPos}) — не перематываем")
                            return
                        }
                        handoverStart = now
                        DiagLog.d(CF_TAG, "призрак звучит (${ghostPos}мс, основной ${mainPos}мс, расхождение ${diff}мс) — мини-переход ${HANDOVER_MS}мс")
                    }
                    handler.postDelayed(this, PENDING_TICK_MS)
                }
                else -> {
                    val diff = kotlin.math.abs(ghostPos - mainPos)
                    if (diff > MAX_HANDOVER_MISMATCH_MS) {
                        abortPending("расхождение во время мини-перехода ${diff}мс > ${MAX_HANDOVER_MISMATCH_MS}мс — не перематываем")
                        return
                    }
                    val t = ((now - handoverStart).toFloat() / HANDOVER_MS).coerceIn(0f, 1f)
                    main.volume = CrossfadeCurve.fadeOut(t)
                    ghost.setVolume(CrossfadeCurve.fadeIn(t))
                    if (t >= 1f) commit() else handler.postDelayed(this, PENDING_TICK_MS)
                }
            }
        }
    }

    /** Фаза 2: призрак звучит с громкостью 1, основной на 0 — теперь он уходит на следующий трек. Призрак НЕ перематывается. */
    private fun commit() {
        pending = false
        handoverStart = -1
        val pos = mainPosition()
        val fade = minOf(pendingFade, main.duration - pos).coerceAtLeast(CrossfadePlanner.MIN_FADE_MS)
        tailMs = (main.duration - pos).coerceAtLeast(0)
        DiagLog.d(CF_TAG, "старт: призрак звучит (${ghost.positionMs}мс, расхождение с основным ${ghost.positionMs - pos}мс), основной pos=${pos}мс → следующий, громкость 0")
        main.volume = 0f
        starting = true
        try {
            advanceMain()
        } finally { starting = false }
        engine.begin(fade, pos, clock.elapsedRealtime(), paused = !main.playWhenReady)
        main.preloadConfiguration = ExoPlayer.PreloadConfiguration.DEFAULT
        handler.removeCallbacks(fadeTick)
        handler.postDelayed(fadeTick, FADE_TICK_MS)
    }

    fun cancel(reason: String) {
        val wasActive = engine.isActive
        val wasPending = pending
        pending = false
        handoverStart = -1
        handler.removeCallbacks(pendingTick)
        if (wasActive || wasPending) DiagLog.d(CF_TAG, "отмена перехода: $reason (фаза=${if (wasActive) engine.phase.name else "1"}, призрак pos=${ghost.positionMs}мс, основной pos=${mainPosition()}мс)")
        noCrossfadeFor = null
        engine.cancel(reason)
        if (wasActive) reportTail()
        handler.removeCallbacks(fadeTick)
        ghost.stop()
        warmedFor = null
        main.volume = 1f
        main.preloadConfiguration = ExoPlayer.PreloadConfiguration.DEFAULT
    }

    fun onIncomingPlaying() {
        if (engine.phase == CrossfadeEngine.Phase.WAITING) DiagLog.d(CF_TAG, "входящий зазвучал — затухание")
        engine.onIncomingPlaying(clock.elapsedRealtime())
    }

    fun onPlayWhenReadyChanged(playWhenReady: Boolean) {
        val now = clock.elapsedRealtime()
        if (!playWhenReady && pending) cancel("пауза до старта перехода")
        if (playWhenReady) {
            engine.resume(now)
            if (engine.isActive) { handler.removeCallbacks(fadeTick); handler.postDelayed(fadeTick, FADE_TICK_MS) }
        } else {
            engine.pause(now)
            handler.removeCallbacks(fadeTick)
        }
    }

    /** Смена трека, начатая не нами (ручной переход, замена очереди, gapless): сбросить прогрев/громкость. */
    fun onForeignTransition() { if (!starting) cancel("смена трека не из кроссфейда") }

    /**
     * Перемотка/ручной переход/удаление трека во время перехода отменяют его.
     *
     * ВАЖНО: после нашего же seekToNextMediaItem() ExoPlayer присылает ВТОРОЕ, асинхронное событие
     * `DISCONTINUITY_REASON_SEEK_ADJUSTMENT` (1@0 → 1@0, когда плейбэк-поток довёл перемотку). Раньше оно принималось за
     * ручную перемотку и мгновенно отменяло переход: призрак глушился, громкость входящего прыгала на 1 — старый трек
     * «вырубался за 6 с до конца», следующий начинался сразу. Поэтому реагируем только на реальные причины.
     */
    fun onDiscontinuity(reason: Int) {
        if (starting || !(engine.isActive || pending)) return
        when (reason) {
            Player.DISCONTINUITY_REASON_SEEK, Player.DISCONTINUITY_REASON_SKIP, Player.DISCONTINUITY_REASON_REMOVE ->
                cancel("перемотка/разрыв позиции (reason=$reason)")
            else -> DiagLog.d(CF_TAG, "разрыв позиции reason=$reason игнорируем (поправка после нашей перемотки)")
        }
    }

    /** Ошибка основного плеера во время перехода. */
    fun onMainError() { if (engine.isActive) cancel("ошибка основного плеера") }

    fun release() {
        handler.removeCallbacks(fadeTick)
        handler.removeCallbacks(pendingTick)
        ghost.release()
    }

    companion object {
        const val WARM_AHEAD_MS = 5_000L
        const val LATE_START_TOLERANCE_MS = 1_000L
        const val FADE_TICK_MS = 40L
        const val PENDING_TICK_MS = 20L
        const val PENDING_TIMEOUT_MS = 1_500L
        /** Мини-переход основной→призрак перед уходом основного на следующий трек. */
        const val HANDOVER_MS = 140L
        /** Расхождение позиций призрака и основного при передаче, после которого кроссфейд отменяется (без перемотки). */
        const val MAX_HANDOVER_MISMATCH_MS = 300L
        /** Упреждение позиции призрака на запуск и задержку вывода. */
        const val GHOST_LEAD_MS = 60L
    }
}
