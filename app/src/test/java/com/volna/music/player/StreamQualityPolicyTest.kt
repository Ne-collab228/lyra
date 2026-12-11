package com.volna.music.player

import com.volna.music.domain.AppSettings
import com.volna.music.domain.model.AudioQuality
import org.junit.Assert.assertEquals
import org.junit.Test

class StreamQualityPolicyTest {
    private val s = AppSettings(streamQualityWifi = AudioQuality.MAX, streamQualityMobile = AudioQuality.LOW)

    @Test fun `wifi uses wifi quality`() = assertEquals(AudioQuality.MAX, StreamQualityPolicy.pick(s, isWifi = true))
    @Test fun `mobile uses mobile quality`() = assertEquals(AudioQuality.LOW, StreamQualityPolicy.pick(s, isWifi = false))
    @Test fun `defaults are high on wifi and normal on mobile`() {
        val d = AppSettings()
        assertEquals(AudioQuality.HIGH, StreamQualityPolicy.pick(d, true))
        assertEquals(AudioQuality.NORMAL, StreamQualityPolicy.pick(d, false))
    }
}
