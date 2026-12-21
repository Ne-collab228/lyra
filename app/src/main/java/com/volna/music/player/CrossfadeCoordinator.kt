package com.volna.music.player

import android.os.Looper
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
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
    /** Ручной кроссфейд: призраку для текущего трека понадобилась бы сеть (стрим при «Экономии трафика» на мобильной сети). */
    private val ghostMayNeedNetwork: (MediaItem) -> Boolean = { false },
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
    private var lateLoggedFor: String? = null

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
            if (manual && engine.phase == CrossfadeEngine.Phase.WAITING) checkManualIncomingAudible()
            // На паузе время перехода не идёт: тик не планируем, возобновит onPlayWhenReadyChanged(true).
            if (engine.tick(clock.elapsedRealtime(), incomingReady = main.playbackState == Player.STATE_READY)) {
                if (!engine.paused) handler.postDelayed(this, FADE_TICK_MS)
            } else {
                DiagLog.d(CF_TAG, "${if (manual) "ручной переход" else "переход"} завершён: ${engine.endReason} (призрак pos=${ghost.positionMs}мс, основной pos=${mainPosition()}мс)")
                reportTail()
                manual = false
            }
        }
    }

    // ───── ручной кроссфейд (next/previous/свайп/выбор в очереди) ─────
    private var manual = false
    private var manualIncomingFrom = -1L
    /** Действия-переключения, ждущие призрака (или конца короткого затухания прошлого призрака); выполняются по порядку. */
    private val manualQueue = ArrayList<() -> Unit>()
    private var manualItem: MediaItem? = null
    private var manualPos = 0L
    private var manualFade = 0L
    private var manualWarmSince = 0L
    private var cutStart = -1L
    private var cutMainFrom = 1f
    private var cutGhostFrom = 0f

    /** Идёт подготовка ручного перехода (отсечка прошлого призрака/прогрев нового), основной ещё на старом треке. */
    val isManualPending get() = manualItem != null || cutStart >= 0

    /**
     * Ручное переключение трека. [action] — само переключение (seekToNext/seekTo(index)/...), координатор гарантированно
     * вызовет его: сразу (кроссфейд невозможен/выключен/пауза) либо через доли секунды, когда призрак подхватит звук
     * уходящего трека. Звук: призрак играет хвост текущего трека, основной сразу переходит на новый на громкости 0,
     * затем короткий equal-power переход.
     */
    fun manualSwitch(action: () -> Unit) {
        if (starting) { action(); return }
        // Идёт подготовка — просто добавляем в очередь (быстрые повторные нажатия не плодят призраков).
        if (isManualPending) { manualQueue += action; return }
        val sec = seconds()
        val item = main.currentMediaItem
        val pos = mainPosition()
        val remaining = main.duration.takeIf { it != C.TIME_UNSET && it > 0 }?.let { it - pos } ?: Long.MAX_VALUE
        val fade = minOf(sec * 1000L, MANUAL_MAX_FADE_MS, remaining)
        val reason = when {
            sec <= 0 -> "кроссфейд выключен"
            item == null -> "нет текущего трека"
            !main.playWhenReady -> "пауза"
            !main.isPlaying -> "основной не играет (буферизация)"
            fade < CrossfadePlanner.MIN_FADE_MS -> "до конца трека ${remaining}мс"
            ghostMayNeedNetwork(item) && main.bufferedPosition - pos < fade + MANUAL_NET_MARGIN_MS ->
                "экономия трафика: призраку нужна сеть (буфер впереди ${main.bufferedPosition - pos}мс)"
            else -> null
        }
        if (reason != null) {
            if (engine.isActive || pending) cancel("ручной переход: $reason")
            DiagLog.d(CF_TAG, "ручной переход без кроссфейда: $reason")
            action()
            return
        }
        // Фаза 1 естественного перехода: сначала отмена (она выполняет накопленные действия), только потом ставим своё —
        // иначе cancel() сразу выполнит и наше действие, и ручной переход превратится в жёсткий обрыв.
        if (!engine.isActive && pending) cancel("ручной переход во время фазы 1")
        manualQueue += action
        manualItem = item
        manualFade = fade
        if (engine.isActive) {
            // Уже идёт переход (ручной или естественный): прошлый призрак гасим за ~100 мс, звук основного поднимаем до 1.
            cutStart = clock.elapsedRealtime()
            cutMainFrom = main.volume
            cutGhostFrom = ghost.volumeNow()
            handler.removeCallbacks(fadeTick)
            DiagLog.d(CF_TAG, "ручной переход: новый пропуск во время перехода — гасим призрак за ${CUT_MS}мс (громкости: основной=$cutMainFrom, призрак=$cutGhostFrom)")
            handler.removeCallbacks(manualTick)
            handler.post(manualTick)
        } else {
            beginManualWarm()
        }
    }

    private fun beginManualWarm() {
        val item = manualItem ?: return
        manualPos = mainPosition()
        ghost.stop() // возможный прогрев для естественного перехода устарел: позиция другая
        warmedFor = null
        manualWarmSince = clock.elapsedRealtime()
        DiagLog.d(CF_TAG, "ручной переход: старт, прогрев призрака ${item.mediaId} с ${manualPos}мс, fade=${manualFade}мс")
        ghost.warm(item, manualPos + MANUAL_WARM_LEAD_MS)
        handler.removeCallbacks(manualTick)
        handler.post(manualTick)
    }

    private val manualTick = object : Runnable {
        override fun run() {
            val now = clock.elapsedRealtime()
            if (cutStart >= 0) {
                val t = ((now - cutStart).toFloat() / CUT_MS).coerceIn(0f, 1f)
                main.volume = cutMainFrom + (1f - cutMainFrom) * t
                ghost.setVolume(cutGhostFrom * (1f - t))
                if (t < 1f) { handler.postDelayed(this, PENDING_TICK_MS); return }
                cutStart = -1
                engine.cancel("ручной переход: призрак погашен")
                reportTail()
                manual = false
                ghost.stop()
                main.volume = 1f
                if (manualQueue.isEmpty()) { manualItem = null; return }
                // основной звучит сам — теперь он снова «уходящий»: фиксируем его текущий трек/позицию
                val item = main.currentMediaItem
                val sec = seconds()
                val remaining = main.duration.takeIf { it != C.TIME_UNSET && it > 0 }?.let { it - mainPosition() } ?: Long.MAX_VALUE
                val fade = minOf(sec * 1000L, MANUAL_MAX_FADE_MS, remaining)
                if (item == null || sec <= 0 || !main.isPlaying || fade < CrossfadePlanner.MIN_FADE_MS) {
                    manualFallback("после отсечки призрака кроссфейд невозможен (fade=${fade}мс)"); return
                }
                manualItem = item
                manualFade = fade
                beginManualWarm()
                return
            }
            val item = manualItem ?: return
            when {
                ghost.error != null -> manualFallback("ошибка призрака ${ghost.error?.errorCodeName}")
                ghost.isWarm(item.mediaId) -> commitManual(item)
                now - manualWarmSince > MANUAL_READY_TIMEOUT_MS -> manualFallback("призрак не готов за ${MANUAL_READY_TIMEOUT_MS}мс")
                else -> handler.postDelayed(this, PENDING_TICK_MS)
            }
        }
    }

    /** Мгновенный переключатель: призрак не получился — выполнить действия как есть (прежнее поведение). */
    private fun manualFallback(reason: String) {
        DiagLog.w(CF_TAG, "ручной кроссфейд отменён: $reason — мгновенное переключение")
        handler.removeCallbacks(manualTick)
        val actions = ArrayList(manualQueue)
        manualQueue.clear()
        manualItem = null
        cutStart = -1
        ghost.stop()
        main.volume = 1f
        runActions(actions)
    }

    private fun runActions(actions: List<() -> Unit>) {
        starting = true
        try { actions.forEach { it() } } finally { starting = false }
    }

    /**
     * Призрак прогрет. Как и в естественном переходе: запускаем его с громкостью 0, пока основной ЕЩЁ звучит, и только когда
     * призрак подтверждённо зазвучал — мини-переход ([HANDOVER_MS]) и само переключение ([commit]). Момента, когда молчат оба, нет.
     */
    private fun commitManual(item: MediaItem) {
        val pos = mainPosition()
        val dur = main.duration.takeIf { it != C.TIME_UNSET && it > 0 }
        val fade = if (dur != null) minOf(manualFade, dur - pos) else manualFade
        if (fade < CrossfadePlanner.MIN_FADE_MS || !main.isPlaying) { manualFallback("перед стартом нельзя: fade=${fade}мс"); return }
        DiagLog.d(CF_TAG, "ручной переход: призрак готов, основной pos=${pos}мс — запуск призрака (громкость 0), fade=${fade}мс (действий: ${manualQueue.size})")
        handler.removeCallbacks(manualTick)
        start(fade, pos)
    }

    /** Входящий звучит, когда играет и по своим часам продвинулся ≥ [AUDIBLE_ADVANCE_MS] (то же правило, что у призрака). */
    private fun checkManualIncomingAudible() {
        if (!main.isPlaying) { manualIncomingFrom = -1; return }
        val p = main.currentPosition
        if (manualIncomingFrom < 0) { manualIncomingFrom = p; return }
        if (p - manualIncomingFrom >= AUDIBLE_ADVANCE_MS) {
            DiagLog.d(CF_TAG, "ручной переход: входящий звучит (pos=${p}мс) — затухание призрака")
            engine.onIncomingPlaying(clock.elapsedRealtime())
        }
    }

    /** Вызывается тикером (~250 мс) во время воспроизведения. */
    fun maybeStart() {
        if (engine.isActive || pending || isManualPending) return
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
            // maybeStart зовут каждые 250 мс: в журнал — один раз на трек
            if (lateLoggedFor != item.mediaId) {
                lateLoggedFor = item.mediaId
                DiagLog.w(CF_TAG, "призрак не готов к ${startAt}мс (pos=$pos, error=${ghost.error?.errorCodeName}) — обычный переход в конце трека")
            }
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
        // ручной: основной ещё звучит, перемотка призрака на громкости 0 неслышна, но лишней она быть не должна — допуск шире
        ghost.start(target, volume = 0f, toleranceMs = if (manualItem != null) MANUAL_SYNC_TOLERANCE_MS else SYNC_TOLERANCE_MS)
        handler.removeCallbacks(pendingTick)
        handler.postDelayed(pendingTick, PENDING_TICK_MS)
    }

    /** Фаза 1 не удалась: обычный gapless в конце трека, основной возвращается на полную громкость, причина — в журнал. */
    private fun abortPending(reason: String) {
        DiagLog.w(CF_TAG, "кроссфейд отменён в фазе 1 (${if (handoverStart >= 0) "мини-переход" else "ожидание призрака"}): $reason — обычный переход в конце трека")
        pending = false
        handoverStart = -1
        handler.removeCallbacks(pendingTick)
        if (manualItem == null) noCrossfadeFor = main.currentMediaItem?.mediaId
        ghost.stop()
        warmedFor = null
        main.volume = 1f
        if (manualItem != null) manualFallback(reason)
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
                handoverStart < 0 && now - pendingSince > (if (manualItem != null) MANUAL_PENDING_TIMEOUT_MS else PENDING_TIMEOUT_MS) ->
                    abortPending("призрак не зазвучал вовремя (pos=${ghostPos}мс)")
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
        val manualCommit = manualItem != null
        val fade = minOf(pendingFade, main.duration - pos).coerceAtLeast(CrossfadePlanner.MIN_FADE_MS)
        tailMs = (main.duration - pos).coerceAtLeast(0)
        DiagLog.d(CF_TAG, "${if (manualCommit) "ручной переход: " else ""}старт: призрак звучит (${ghost.positionMs}мс, расхождение с основным ${ghost.positionMs - pos}мс), основной pos=${pos}мс → следующий, громкость 0")
        main.volume = 0f
        starting = true
        try {
            if (manualCommit) {
                val actions = ArrayList(manualQueue)
                manualQueue.clear()
                manualItem = null
                manual = true
                manualIncomingFrom = -1
                actions.forEach { it() }
            } else advanceMain()
        } finally { starting = false }
        if (manualCommit) engine.begin(fade, pos, clock.elapsedRealtime(), paused = !main.playWhenReady, hardWaitMs = MANUAL_HARD_WAIT_MS, hardWaitFadeMs = MANUAL_HARD_WAIT_FADE_MS)
        else engine.begin(fade, pos, clock.elapsedRealtime(), paused = !main.playWhenReady)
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
        val wasManual = isManualPending || manual
        if (isManualPending) {
            handler.removeCallbacks(manualTick)
            val actions = ArrayList(manualQueue)
            manualQueue.clear(); manualItem = null; cutStart = -1
            DiagLog.d(CF_TAG, "отмена ручного перехода (до переключения): $reason — действий выполняем сразу: ${actions.size}")
            ghost.stop(); main.volume = 1f
            runActions(actions)
        }
        manual = false
        if (wasActive || wasPending || wasManual) DiagLog.d(CF_TAG, "отмена перехода: $reason (фаза=${if (wasActive) engine.phase.name else "1"}, призрак pos=${ghost.positionMs}мс, основной pos=${mainPosition()}мс)")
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
        if (manual) return // ручной переход ждёт ≥${AUDIBLE_ADVANCE_MS}мс собственной позиции: checkManualIncomingAudible
        if (engine.phase == CrossfadeEngine.Phase.WAITING) DiagLog.d(CF_TAG, "входящий зазвучал — затухание")
        engine.onIncomingPlaying(clock.elapsedRealtime())
    }

    fun onPlayWhenReadyChanged(playWhenReady: Boolean) {
        val now = clock.elapsedRealtime()
        if (!playWhenReady && (pending || isManualPending)) cancel("пауза до старта перехода")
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
        if (starting || !(engine.isActive || pending || isManualPending)) return
        when (reason) {
            Player.DISCONTINUITY_REASON_SEEK, Player.DISCONTINUITY_REASON_SKIP, Player.DISCONTINUITY_REASON_REMOVE ->
                cancel("перемотка/разрыв позиции (reason=$reason)")
            else -> DiagLog.d(CF_TAG, "разрыв позиции reason=$reason игнорируем (поправка после нашей перемотки)")
        }
    }

    /** Ошибка основного плеера во время перехода. */
    fun onMainError() { if (engine.isActive) cancel("ошибка основного плеера") }

    fun release() {
        handler.removeCallbacks(manualTick)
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
        /** Ручной переход короче естественного. */
        const val MANUAL_MAX_FADE_MS = 2_500L
        /** Погасить прошлый призрак при повторном пропуске. */
        const val CUT_MS = 100L
        /** Призрак не READY за это время — мгновенное переключение. */
        const val MANUAL_READY_TIMEOUT_MS = 300L
        /** Призрак прогревается с упреждением: пока он готовится, основной уйдёт вперёд. */
        const val MANUAL_WARM_LEAD_MS = 120L
        const val MANUAL_NET_MARGIN_MS = 500L
        /** Ручной переход: допуск рассинхрона призрака при старте (шире естественного, без перемотки). */
        const val MANUAL_SYNC_TOLERANCE_MS = 300L
        /** Ручной переход: призрак должен зазвучать за это время, иначе мгновенное переключение. */
        const val MANUAL_PENDING_TIMEOUT_MS = 1_000L
        /** Ручной переход: сколько ждём входящий (медленная сеть), потом гасим уходящий за [MANUAL_HARD_WAIT_FADE_MS]. */
        const val MANUAL_HARD_WAIT_MS = 3_000L
        const val MANUAL_HARD_WAIT_FADE_MS = 300L
    }
}
