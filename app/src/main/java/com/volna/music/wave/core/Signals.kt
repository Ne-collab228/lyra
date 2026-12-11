package com.volna.music.wave.core

import com.volna.music.domain.WaveCharacter
import com.volna.music.wave.WaveConfig
import kotlin.math.min

/** Результат оценки события воспроизведения. */
data class SignalResult(val weight: Double, val accidental: Boolean = false, val isNegative: Boolean = weight < 0)

object Signals {
    /** Базовый вес по доле прослушанного (таблица 2.1), без поправок. */
    fun baseByFraction(cfg: WaveConfig, f: Double, playedMs: Long): Double = when {
        f >= cfg.fComplete -> cfg.wComplete
        f >= cfg.fAlmost -> cfg.wAlmost
        f >= cfg.fNeutral -> cfg.wNeutral
        playedMs < cfg.earlySkipMs || f < cfg.fSkip -> cfg.wEarlySkip
        else -> cfg.wSkip
    }

    fun fraction(playedMs: Long, durationMs: Long): Double =
        if (durationMs <= 0) 1.0 else (playedMs.toDouble() / durationMs).coerceIn(0.0, 1.0)

    /**
     * Вес «Пропуска».
     * @param known трек в лайках или слушался ≥ [WaveConfig.knownPlaysThreshold] раз — «скорее не сейчас».
     * @param streak номер этого пропуска подряд (1 — первый).
     * @param coldStart профиль ещё мал (events < coldStartEvents): реакции сильнее.
     * @param isWave событие из волны; вне волны пропуск значит меньше.
     */
    fun skip(
        cfg: WaveConfig, positionMs: Long, durationMs: Long, known: Boolean, streak: Int,
        character: WaveCharacter, coldStart: Boolean, isWave: Boolean,
    ): SignalResult {
        if (positionMs < cfg.accidentalSkipMs) return SignalResult(0.0, accidental = true)
        val f = fraction(positionMs, durationMs)
        var w = baseByFraction(cfg, f, positionMs)
        if (w < 0) {
            if (known) w *= cfg.skipOfKnownFactor
            if (isWave) {
                val idx = (streak - 1).coerceIn(0, cfg.skipStreakFactors.lastIndex)
                w *= cfg.skipStreakFactors[idx]
                w = w.coerceAtLeast(cfg.skipFloor)
            } else w *= cfg.nonWaveSkipFactor
            if (character == WaveCharacter.DISCOVER) w *= cfg.discoverSkipFactor
            if (coldStart) w *= cfg.coldLearningFactor
        }
        return SignalResult(w)
    }

    fun complete(cfg: WaveConfig, playedMs: Long, durationMs: Long): SignalResult {
        val f = fraction(playedMs, durationMs)
        return SignalResult(baseByFraction(cfg, f, playedMs))
    }

    fun like(cfg: WaveConfig, character: WaveCharacter): Double =
        cfg.wLike * if (character == WaveCharacter.DISCOVER) cfg.discoverLikeFactor else 1.0
}
