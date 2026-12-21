package com.volna.music.player

import com.volna.music.domain.model.Track
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Equal-power кривая: суммарная мощность out²+in² постоянна, «провала» громкости посередине нет. */
object CrossfadeCurve {
    /** [t] в 0..1 — доля пройденного перехода. */
    fun fadeOut(t: Float): Float = cos(t.coerceIn(0f, 1f) * (PI / 2).toFloat())
    fun fadeIn(t: Float): Float = sin(t.coerceIn(0f, 1f) * (PI / 2).toFloat())
}

/** Решает, нужен ли кроссфейд и какой длины. Без зависимостей от Android. */
object CrossfadePlanner {
    const val MIN_FADE_MS = 500L
    const val MAX_SECONDS = 12

    /**
     * @return длина перехода, мс; 0 — переход обычный. Короткие треки (< 2×N) укорачивают N: переход не длиннее
     *  половины текущего и (если длительность известна) половины следующего трека.
     */
    fun fadeMs(seconds: Int, currentDurationMs: Long, nextDurationMs: Long?): Long {
        val want = seconds.coerceIn(0, MAX_SECONDS) * 1000L
        if (want <= 0 || currentDurationMs <= 0) return 0
        var fade = minOf(want, currentDurationMs / 2)
        if (nextDurationMs != null && nextDurationMs > 0) fade = minOf(fade, nextDurationMs / 2)
        return if (fade < MIN_FADE_MS) 0 else fade
    }

    /** Умный режим: соседние треки одного альбома не смешиваем (там часто сплошной микс). */
    fun blocksSameAlbum(current: Track?, next: Track?, enabled: Boolean): Boolean {
        if (!enabled) return false
        val a = current?.album?.id ?: return false
        return a == next?.album?.id
    }
}

/**
 * Автомат перехода. Входящий трек — основной плеер (он же в MediaSession, трекере и очереди), уходящий —
 * «призрак»: второй плеер доигрывает хвост предыдущего трека с затухающей громкостью.
 * Время подаёт вызывающий ([tick]) — тесты управляют им вручную; пауза не тратит время перехода.
 */
class CrossfadeEngine(
    private val voices: Voices,
    private val maxWaitMs: Long = 2_500L,
    /** Абсолютный предел ожидания входящего, даже если он всё ещё не READY (иначе призрак доиграет трек до конца). */
    private val hardMaxWaitMs: Long = 20_000L,
) {

    interface Voices {
        fun startOutgoing(positionMs: Long)
        fun setOutgoingVolume(v: Float)
        fun setIncomingVolume(v: Float)
        fun pauseOutgoing()
        fun resumeOutgoing()
        fun stopOutgoing()
    }

    enum class Phase { IDLE, WAITING, FADING }

    var phase = Phase.IDLE
        private set
    val isActive get() = phase != Phase.IDLE
    var paused = false
        private set

    /** Почему последний переход закончился/отменился (для журнала; engine без зависимостей от Android). */
    var endReason: String = ""
        private set

    private var fadeMs = 0L
    private var hardLimitMs = hardMaxWaitMs
    private var hardLimitFadeMs = 0L
    private var elapsedMs = 0L
    private var lastAt = 0L

    /** Сколько миллисекунд призрак реально звучал (без пауз) с начала последнего перехода. */
    var ghostPlayedMs = 0L
        private set

    /** Уходящий уже играет с volume 1; затухание начнётся, когда входящий реально зазвучит ([onIncomingPlaying]). */
    /**
     * @param hardWaitMs предел ожидания входящего для этого перехода (ручной переход ждёт недолго, а не [hardMaxWaitMs]).
     * @param hardWaitFadeMs если > 0, по пределу ожидания уходящий не обрывается, а плавно затухает за это время.
     */
    fun begin(
        fadeMs: Long, ghostPositionMs: Long, now: Long, paused: Boolean = false,
        hardWaitMs: Long = hardMaxWaitMs, hardWaitFadeMs: Long = 0L,
    ) {
        if (isActive) cancel("новый переход")
        this.fadeMs = fadeMs
        hardLimitMs = hardWaitMs
        hardLimitFadeMs = hardWaitFadeMs
        elapsedMs = 0
        ghostPlayedMs = 0
        lastAt = now
        this.paused = paused
        phase = Phase.WAITING
        voices.setIncomingVolume(0f)
        voices.setOutgoingVolume(1f)
        voices.startOutgoing(ghostPositionMs)
        if (paused) voices.pauseOutgoing()
    }

    fun onIncomingPlaying(now: Long) {
        if (phase != Phase.WAITING) return
        advance(now)
        phase = Phase.FADING
        elapsedMs = 0
        apply()
    }

    fun pause(now: Long) {
        if (!isActive || paused) return
        advance(now)
        paused = true
        voices.pauseOutgoing()
    }

    fun resume(now: Long) {
        if (!isActive || !paused) return
        lastAt = now
        paused = false
        voices.resumeOutgoing()
    }

    /**
     * @param incomingReady основной плеер готов играть (READY). Пока он не готов (буферизация нового трека),
     *  WAITING не обрывается по таймауту — призрак продолжает звучать, а не глохнет в тишину; только по [hardMaxWaitMs].
     * @return true, пока переход продолжается и нужны новые тики.
     */
    fun tick(now: Long, incomingReady: Boolean = true): Boolean {
        if (!isActive) return false
        advance(now)
        when (phase) {
            Phase.WAITING -> when {
                elapsedMs >= hardLimitMs && hardLimitFadeMs > 0 -> {
                    // входящий так и не зазвучал (медленная сеть): не оставляем старый трек на полной громкости — гасим его
                    fadeMs = hardLimitFadeMs
                    phase = Phase.FADING
                    elapsedMs = 0
                    endReason = "входящий не зазвучал за ${hardLimitMs}мс: затухание уходящего"
                    apply()
                }
                elapsedMs >= hardLimitMs -> { finish("входящий не зазвучал за ${hardLimitMs}мс"); return false }
                elapsedMs >= maxWaitMs && incomingReady -> { finish("входящий готов, но не зазвучал за ${maxWaitMs}мс"); return false }
            }
            Phase.FADING -> { apply(); if (elapsedMs >= fadeMs) { finish("затухание завершено"); return false } }
            Phase.IDLE -> return false
        }
        return true
    }

    /** Перемотка/ручной переход/смена очереди: уходящий глушится, входящий — на полную громкость. */
    fun cancel(reason: String = "отмена") {
        if (!isActive) return
        finish(reason)
    }

    private fun advance(now: Long) {
        if (!paused) { val d = (now - lastAt).coerceAtLeast(0); elapsedMs += d; ghostPlayedMs += d }
        lastAt = now
    }

    private fun apply() {
        val t = if (fadeMs <= 0) 1f else (elapsedMs.toFloat() / fadeMs).coerceIn(0f, 1f)
        voices.setOutgoingVolume(CrossfadeCurve.fadeOut(t))
        voices.setIncomingVolume(CrossfadeCurve.fadeIn(t))
    }

    private fun finish(reason: String) {
        endReason = reason
        phase = Phase.IDLE
        paused = false
        voices.stopOutgoing()
        voices.setIncomingVolume(1f)
    }
}
