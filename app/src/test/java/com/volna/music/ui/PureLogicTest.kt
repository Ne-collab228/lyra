package com.volna.music.ui

import com.volna.music.domain.model.AudioQuality
import com.volna.music.domain.model.Track
import com.volna.music.ui.components.DownloadEstimate
import com.volna.music.ui.components.formatBytes
import com.volna.music.ui.components.formatDuration
import com.volna.music.ui.components.pluralRu
import com.volna.music.ui.components.tracksCountText
import com.volna.music.ui.screens.home.greetingFor
import com.volna.music.ui.screens.search.YoutubeLink
import com.volna.music.ui.screens.search.YoutubeLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PureLogicTest {
    @Test fun parsesWatchLinks() {
        assertEquals(YoutubeLink.Video("dQw4w9WgXcQ"), YoutubeLinks.parse("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertEquals(YoutubeLink.Video("dQw4w9WgXcQ"), YoutubeLinks.parse("https://music.youtube.com/watch?v=dQw4w9WgXcQ&si=abc"))
        assertEquals(YoutubeLink.Video("dQw4w9WgXcQ", "RDAMVMdQw4w9WgXcQ"), YoutubeLinks.parse("https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=RDAMVMdQw4w9WgXcQ"))
        assertEquals(YoutubeLink.Video("dQw4w9WgXcQ"), YoutubeLinks.parse("m.youtube.com/watch?v=dQw4w9WgXcQ"))
    }

    @Test fun parsesShortAndOtherLinks() {
        assertEquals(YoutubeLink.Video("dQw4w9WgXcQ"), YoutubeLinks.parse("https://youtu.be/dQw4w9WgXcQ?t=12"))
        assertEquals(YoutubeLink.Video("dQw4w9WgXcQ"), YoutubeLinks.parse("https://www.youtube.com/shorts/dQw4w9WgXcQ"))
        assertEquals(YoutubeLink.Video("dQw4w9WgXcQ"), YoutubeLinks.parse("https://www.youtube.com/live/dQw4w9WgXcQ"))
        assertEquals(YoutubeLink.Playlist("PLabc123"), YoutubeLinks.parse("https://www.youtube.com/playlist?list=PLabc123"))
        assertEquals(YoutubeLink.Channel("UCabcdef"), YoutubeLinks.parse("https://music.youtube.com/channel/UCabcdef"))
    }

    @Test fun rejectsNonLinks() {
        assertNull(YoutubeLinks.parse("lumen drift"))
        assertNull(YoutubeLinks.parse("https://example.com/watch?v=dQw4w9WgXcQ"))
        assertNull(YoutubeLinks.parse("https://youtube.com/watch?v=short"))
        assertNull(YoutubeLinks.parse(""))
    }

    @Test fun downloadEstimateUsesRatesPerMinute() {
        val tracks = listOf(Track("a", "A", durationMs = 10 * 60_000L))
        val mb = { q: AudioQuality -> DownloadEstimate.bytes(tracks, q) / 1024.0 / 1024.0 }
        assertEquals(4.0, mb(AudioQuality.LOW), 0.01)
        assertEquals(10.0, mb(AudioQuality.NORMAL), 0.01)
        assertEquals(12.0, mb(AudioQuality.HIGH), 0.01)
        assertEquals(19.0, mb(AudioQuality.MAX), 0.01)
    }

    @Test fun estimateAssumesDefaultDurationWhenUnknown() {
        val bytes = DownloadEstimate.bytes(listOf(Track("a", "A")), AudioQuality.NORMAL)
        assertEquals(3.5, bytes / 1024.0 / 1024.0, 0.01)
    }

    @Test fun formatsDurationAndBytes() {
        assertEquals("1:23", formatDuration(83_000))
        assertEquals("1:02:05", formatDuration(3_725_000))
        assertEquals("0:00", formatDuration(-5))
        assertEquals("0 МБ", formatBytes(0))
        assertEquals("<1 МБ", formatBytes(1000))
        assertTrue(formatBytes(5L * 1024 * 1024 * 1024).contains("ГБ"))
    }

    @Test fun pluralsInRussian() {
        assertEquals("1 трек", tracksCountText(1))
        assertEquals("3 трека", tracksCountText(3))
        assertEquals("5 треков", tracksCountText(5))
        assertEquals("11 треков", tracksCountText(11))
        assertEquals("21 трек", tracksCountText(21))
        assertEquals("минут", pluralRu(12, "минута", "минуты", "минут"))
    }

    @Test fun greetingDependsOnHour() {
        assertEquals("Доброе утро", greetingFor(8))
        assertEquals("Добрый день", greetingFor(14))
        assertEquals("Добрый вечер", greetingFor(20))
        assertEquals("Доброй ночи", greetingFor(2))
    }
}
