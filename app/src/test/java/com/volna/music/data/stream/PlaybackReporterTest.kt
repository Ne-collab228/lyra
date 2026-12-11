package com.volna.music.data.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackReporterTest {
    @Test fun cpnIs16UrlSafeChars() {
        repeat(50) { assertTrue(Regex("[A-Za-z0-9_-]{16}").matches(PlaybackReporterImpl.newCpn())) }
    }

    @Test fun queries() {
        assertEquals("ver=2&c=WEB_REMIX&cpn=abc", PlaybackReporterImpl.buildPlaybackQuery("abc"))
        assertEquals(
            "ver=2&c=WEB_REMIX&cpn=abc&st=0.000&et=30.500&cmt=30.500&rt=31.250&final=0",
            PlaybackReporterImpl.buildWatchtimeQuery("abc", 0, 30500, 31.25, false),
        )
        assertTrue(PlaybackReporterImpl.buildWatchtimeQuery("abc", 0, 1000, 1.0, true).endsWith("final=1"))
    }

    @Test fun appendQuery() {
        assertEquals("https://a/b?x=1&ver=2", PlaybackReporterImpl.appendQuery("https://a/b?x=1", "ver=2"))
        assertEquals("https://a/b?ver=2", PlaybackReporterImpl.appendQuery("https://a/b", "ver=2"))
    }
}
