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
            if (engine.tick(clock.elapsedRealtime())) { if (!engine.paused) handler.postDelayed(this, FADE_TICK_MS) }
            else { DiagLog.d(CF_TAG, "переход завершён (фаза=${engine.phase})"); reportTail() }
        }
    }

    /** Вызывается тикером (~250 мс) во время воспроизведения. */
    fun maybeStart() {
        if (engine.isActive || pending) return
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
        val pos = main.currentPosition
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

    /** Фаза 1: запускаем призрак с упреждением; основной НЕ трогаем — уходящий трек звучит без разрыва. */
    private fun start(fade: Long, pos: Long) {
        pendingFade = fade
        pendingSince = clock.elapsedRealtime()
        val target = pos + GHOST_LEAD_MS
        pendingFrom = if (ghost.positionMs in (target - SYNC_TOLERANCE_MS)..target) ghost.positionMs - 1 else target - 1
        DiagLog.d(CF_TAG, "старт фазы 1: призрак с ${target}мс, основной пока звучит (pos=${pos}мс, fade=${fade}мс)")
        pending = true
        ghost.start(target)
        handler.removeCallbacks(pendingTick)
        handler.postDelayed(pendingTick, PENDING_TICK_MS)
    }

    private val pendingTick = object : Runnable {
        override fun run() {
            if (!pending) return
            val left = main.duration - main.currentPosition
            when {
                ghost.error != null || clock.elapsedRealtime() - pendingSince > PENDING_TIMEOUT_MS || left < 300 -> {
                    DiagLog.w(CF_TAG, "призрак не зазвучал вовремя — обычный переход в конце трека")
                    pending = false
                    ghost.stop()
                    warmedFor = null
                }
                ghost.isAudible(pendingFrom) && main.isPlaying -> commit()
                else -> handler.postDelayed(this, PENDING_TICK_MS)
            }
        }
    }

    /** Фаза 2: призрак звучит — теперь основной уходит на следующий трек с громкостью 0. */
    private fun commit() {
        pending = false
        val pos = main.currentPosition
        val fade = minOf(pendingFade, main.duration - pos).coerceAtLeast(CrossfadePlanner.MIN_FADE_MS)
        if (kotlin.math.abs(ghost.positionMs - pos) > SYNC_TOLERANCE_MS) ghost.seekTo(pos)
        tailMs = (main.duration - pos).coerceAtLeast(0)
        DiagLog.d(CF_TAG, "старт: призрак звучит (${ghost.positionMs}мс), основной pos=${pos}мс → следующий, громкость 0")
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
        pending = false
        handler.removeCallbacks(pendingTick)
        if (wasActive) DiagLog.d(CF_TAG, "отмена перехода: $reason")
        engine.cancel()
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
        const val PENDING_TIMEOUT_MS = 800L
        /** Упреждение позиции призрака на запуск и задержку вывода. */
        const val GHOST_LEAD_MS = 60L
    }
}
