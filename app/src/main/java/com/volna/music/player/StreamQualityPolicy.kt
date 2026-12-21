package com.volna.music.player

import com.volna.music.domain.AppSettings
import com.volna.music.domain.model.AudioQuality

/** Качество стрима по типу сети: Wi-Fi/Ethernet (без трафика) — одна настройка, мобильная сеть — другая. */
object StreamQualityPolicy {
    fun pick(settings: AppSettings, isWifi: Boolean): AudioQuality =
        if (isWifi) settings.streamQualityWifi else {
            val q = settings.streamQualityMobile
            // «Экономия трафика на мобильной сети»: на ступень ниже выбранной (меньше битрейт)
            if (settings.dataSaverMobile) saverStep(q) else q
        }

    fun saverStep(q: AudioQuality): AudioQuality = when (q) {
        AudioQuality.MAX -> AudioQuality.HIGH
        AudioQuality.HIGH -> AudioQuality.NORMAL
        AudioQuality.NORMAL -> AudioQuality.NORMAL // 251 при VBR ≈ 129 кбит/с — уже экономно, ниже только «Низкое» по выбору
        AudioQuality.LOW -> AudioQuality.LOW
    }
}
