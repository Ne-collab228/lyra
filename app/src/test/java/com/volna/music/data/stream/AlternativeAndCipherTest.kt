package com.volna.music.data.stream

import com.volna.music.data.auth.WebRemix
import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlternativeAndCipherTest {
    private fun t(id: String, title: String, artist: String, dur: Long?, video: Boolean = false) =
        Track(id, title, listOf(ArtistRef(null, artist)), durationMs = dur, isVideo = video)

    private val orig = t("orig", "Bohemian Rhapsody", "Queen", 354_000, video = true)

    @Test fun picksSongWithSimilarDurationAndDifferentId() {
        val c = listOf(
            orig,
            t("far", "Bohemian Rhapsody", "Queen", 400_000),
            t("other", "Another One Bites the Dust", "Queen", 354_000),
            t("cover", "Bohemian Rhapsody (Cover)", "Someone", 355_000, video = true),
            t("good", "Bohemian Rhapsody (Remastered 2011)", "Queen", 355_500),
        )
        assertEquals("good", AlternativePicker.pick(orig, c)?.videoId)
    }

    @Test fun durationToleranceIsThreeSeconds() {
        assertNotNull(AlternativePicker.pick(orig, listOf(t("a", "Bohemian Rhapsody", "Queen", 357_000))))
        assertNull(AlternativePicker.pick(orig, listOf(t("a", "Bohemian Rhapsody", "Queen", 357_001))))
    }

    @Test fun songPreferredOverVideoAndArtistMatters() {
        val c = listOf(t("vid", "Bohemian Rhapsody", "Queen", 354_000, video = true), t("song", "Bohemian Rhapsody", "Queen", 354_000))
        assertEquals("song", AlternativePicker.pick(orig, c)?.videoId)
        val c2 = listOf(t("x", "Bohemian Rhapsody", "Tribute Band", 354_000), t("y", "Bohemian Rhapsody", "Queen", 354_500))
        assertEquals("y", AlternativePicker.pick(orig, c2)?.videoId)
    }

    @Test fun nothingSuitable() {
        assertNull(AlternativePicker.pick(orig, listOf(orig, t("z", "Totally Different", "Queen", 354_000))))
        assertNull(AlternativePicker.pick(orig, emptyList()))
    }

    @Test fun cipherParsingAndSignature() {
        val p = CipherUtil.parse("s=AB%3DC&sp=sig&url=https%3A%2F%2Fg.com%2Fv%3Fa%3D1%26b%3D2")!!
        assertEquals("AB=C", p.s)
        assertEquals("sig", p.sp)
        assertEquals("https://g.com/v?a=1&b=2", p.url)
        assertEquals("https://g.com/v?a=1&b=2&sig=XY%3D", CipherUtil.withSignature(p, "XY="))
        assertNull(CipherUtil.parse("sp=sig"))
        assertTrue(CipherUtil.hasN("https://g/v?a=1&n=zz"))
        assertFalse(CipherUtil.hasN("https://g/v?a=1&xn=zz"))
    }

    @Test fun cipherFormatParsedFromResponse() {
        val p = PlayerResponseParser.parse(
            """{"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[{"itag":251,"mimeType":"audio/webm","bitrate":1,"signatureCipher":"s=a&sp=sig&url=u"}]}}""",
        )
        val f = p.formats.single()
        assertTrue(f.hasCipher)
        assertTrue(f.isUsable)
        assertEquals("s=a&sp=sig&url=u", f.cipher)
    }

    @Test fun visitorDataIsDecoded() {
        assertEquals("CgtAbc==", WebRemix.normalizeVisitor("CgtAbc%3D%3D"))
        assertEquals("CgtAbc==", WebRemix.normalizeVisitor("CgtAbc=="))
    }

    @Test fun trustRequiresHistoryAndNoRecentFailures() {
        assertFalse(ClientStats(ok = 4).trusted())
        assertTrue(ClientStats(ok = 5).trusted())
        assertFalse(ClientStats(ok = 20, fail = 3).trusted())
        assertFalse(ClientStats(ok = 20, lateFails = 1).trusted())
        assertFalse(ClientStats(ok = 20, consecutiveFails = 1).trusted())
    }
}
