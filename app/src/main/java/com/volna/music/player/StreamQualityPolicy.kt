package com.volna.music.player

import com.volna.music.domain.AppSettings
import com.volna.music.domain.model.AudioQuality

/** Качество стрима по типу сети: Wi-Fi/Ethernet (без трафика) — одна настройка, мобильная сеть — другая. */
object StreamQualityPolicy {
    fun pick(settings: AppSettings, isWifi: Boolean): AudioQuality =
        if (isWifi) settings.streamQualityWifi else settings.streamQualityMobile
}
