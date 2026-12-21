package com.volna.music.domain

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.StateFlow

/** Уровни трёх полос звука, 0..1: бас, середина, верх. */
@Immutable
data class Bands(val bass: Float = 0f, val mid: Float = 0f, val treble: Float = 0f) {
    val isSilent: Boolean get() = bass < 0.02f && mid < 0.02f && treble < 0.02f

    companion object {
        val Silent = Bands()
    }
}

/**
 * Источник уровней звука для визуализации (экран «Волна»). Реализация шаг 1 — синтетический сигнал,
 * шаг 2 — FFT из AudioProcessor плеера. Поток должен отдавать значения только пока есть подписчики
 * (подписка = экран на переднем плане и музыка играет), в тишине — [Bands.Silent].
 */
interface AudioLevels {
    val levels: StateFlow<Bands>
}
