package com.volna.music.data.stream

import com.volna.music.domain.model.AudioQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QualityMapperTest {
    private fun f(itag: Int, br: Int = 100_000, url: String? = "https://x/$itag", mime: String = "audio/mp4", drc: Boolean = false, def: Boolean = true, muxed: Boolean = false) =
        PlayerFormat(itag, mime, url, bitrate = br, averageBitrate = br, isDrc = drc, isDefaultTrack = def, muxed = muxed)

    private val guest = listOf(f(139, 49_000), f(140, 130_000), f(249, 46_000, mime = "audio/webm"), f(250, 61_000, mime = "audio/webm"), f(251, 129_000, mime = "audio/webm"))

    private fun pick(q: AudioQuality, l: List<PlayerFormat> = guest) = QualityMapper.pick(l, q)?.itag

    @Test fun tableForGuestFormats() {
        assertEquals(249, pick(AudioQuality.LOW))
        assertEquals(251, pick(AudioQuality.NORMAL))
        assertEquals(251, pick(AudioQuality.HIGH))
        assertEquals(251, pick(AudioQuality.MAX)) // 774/141 нет → 251
    }

    @Test fun aacOnlyFormatListsStillWork() {
        val aac = listOf(f(139, 49_000), f(140, 130_000))
        assertEquals(139, pick(AudioQuality.LOW, aac))
        assertEquals(140, pick(AudioQuality.NORMAL, aac))
        assertEquals(140, pick(AudioQuality.HIGH, aac))
        assertEquals(140, pick(AudioQuality.MAX, aac))
    }

    @Test fun opusIsPreferredWhenPresent() {
        for (q in AudioQuality.entries) {
            val itag = pick(q)!!
            assertEquals("quality $q", true, itag in setOf(249, 250, 251))
        }
    }

    @Test fun maxPrefersPremiumItags() {
        val l = guest + f(141, 256_000) + f(774, 256_000, mime = "audio/webm")
        assertEquals(774, pick(AudioQuality.MAX, l))
        assertEquals(141, pick(AudioQuality.MAX, l.filter { it.itag != 774 }))
        assertEquals(251, pick(AudioQuality.HIGH, l))
    }

    @Test fun fallbackChain() {
        assertEquals(139, pick(AudioQuality.LOW, listOf(f(139), f(140))))
        assertEquals(140, pick(AudioQuality.LOW, listOf(f(140))))
        assertEquals(251, pick(AudioQuality.NORMAL, listOf(f(251))))
        assertEquals(140, pick(AudioQuality.HIGH, listOf(f(140), f(139))))
    }

    @Test fun unknownItagsPickClosestBitrate() {
        val l = listOf(f(599, 31_000), f(600, 150_000, mime = "audio/webm"))
        assertEquals(599, pick(AudioQuality.LOW, l))
        assertEquals(600, pick(AudioQuality.HIGH, l))
    }

    @Test fun skipsCipherDrcAndDubbedTracks() {
        val l = listOf(f(251, drc = true), f(251, def = false), f(140, url = null), f(139))
        // чистых 251 нет; 140 без url; берём ближайший из чистых — 139
        assertEquals(139, pick(AudioQuality.HIGH, l))
        // если остался только drc — лучше он, чем ничего
        assertEquals(251, pick(AudioQuality.HIGH, listOf(f(251, drc = true))))
    }

    @Test fun muxedItag18IsLastResort() {
        val m = f(18, 192_000, mime = "video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"", muxed = true)
        assertEquals(18, pick(AudioQuality.HIGH, listOf(m)))
        assertEquals(140, pick(AudioQuality.HIGH, listOf(m, f(140))))
        assertNull(pick(AudioQuality.HIGH, emptyList()))
    }
}
