package com.volna.music.data.stream

import com.volna.music.domain.model.AudioQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerResponseParserTest {
    private fun res(name: String) = javaClass.classLoader!!.getResource(name)!!.readText()

    @Test fun realVisionOsResponse() {
        val p = PlayerResponseParser.parse(res("player_visionos_ok.json"))
        assertTrue(p.isOk)
        assertEquals(213_000L, p.durationMs)
        assertEquals(21540L, p.expiresInSeconds)
        assertTrue(p.hasSabr)
        assertTrue(p.hasHls)
        assertEquals(setOf(139, 140, 249, 250, 251), p.directAudio.map { it.itag }.toSet())
        assertEquals(0, p.cipherAudioCount)
        assertNotNull(p.videostatsPlaybackUrl)
        assertNotNull(p.videostatsWatchtimeUrl)
        assertTrue(p.videostatsPlaybackUrl!!.startsWith("https://"))
        val f140 = p.formats.first { it.itag == 140 }
        assertEquals(3_449_447L, f140.contentLength)
        assertEquals(129_502, f140.averageBitrate)
        assertFalse(f140.url!!.contains("&n="))
    }

    @Test fun realResponseQualityMapping() {
        val p = PlayerResponseParser.parse(res("player_visionos_ok.json"))
        assertEquals(249, QualityMapper.pick(p.formats, AudioQuality.LOW)!!.itag)
        assertEquals(140, QualityMapper.pick(p.formats, AudioQuality.NORMAL)!!.itag)
        assertEquals(251, QualityMapper.pick(p.formats, AudioQuality.HIGH)!!.itag)
        assertEquals(251, QualityMapper.pick(p.formats, AudioQuality.MAX)!!.itag)
    }

    @Test fun realUnplayableResponse() {
        val p = PlayerResponseParser.parse(res("player_visionos_track2.json"))
        assertFalse(p.isOk)
        assertEquals("UNPLAYABLE", p.status)
        assertTrue(p.formats.isEmpty())
        assertNull(p.videostatsPlaybackUrl)
    }

    @Test fun cipherAndMuxedFormats() {
        val json = """{"playabilityStatus":{"status":"OK"},"streamingData":{"expiresInSeconds":"100",
          "adaptiveFormats":[{"itag":140,"mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","bitrate":130000,"signatureCipher":"s=x&url=y"},
            {"itag":251,"mimeType":"audio/webm","bitrate":160000,"url":"https://g/v?xtags=drc%3D1"}],
          "formats":[{"itag":18,"mimeType":"video/mp4; codecs=\"avc1, mp4a\"","bitrate":500000,"url":"https://g/18"}]}}"""
        val p = PlayerResponseParser.parse(json)
        assertEquals(1, p.cipherAudioCount)
        assertTrue(p.formats.first { it.itag == 251 }.isDrc)
        assertTrue(p.formats.first { it.itag == 18 }.muxed)
        assertEquals(140, QualityMapper.pick(p.formats.filter { it.itag != 251 }, AudioQuality.HIGH)!!.itag) // шифр теперь считается пригодным
        assertEquals(18, QualityMapper.pick(p.formats.filter { it.itag == 18 }, AudioQuality.HIGH)!!.itag)
    }
}
