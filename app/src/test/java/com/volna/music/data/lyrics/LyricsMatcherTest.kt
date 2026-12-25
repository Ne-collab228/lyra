package com.volna.music.data.lyrics

import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LyricsMatcherTest {
    private val lrc = "[00:10.00] one\n[00:20.00] two"

    private fun track(title: String = "Song", vararg artists: String = arrayOf("Artist"), durationMs: Long? = 200_000, isVideo: Boolean = false) =
        Track("v", title, artists.map { ArtistRef(null, it) }, durationMs = durationMs, isVideo = isVideo)

    private fun cand(title: String = "Song", artist: String = "Artist", duration: Double? = 200.0, lrc: String? = this.lrc, album: String? = null) =
        LyricsCandidate(title, artist, album, duration, lrc)

    private fun pick(t: Track, vararg c: LyricsCandidate) = LyricsMatcher.query(t)?.let { LyricsMatcher.pick(it, c.toList()) }

    @Test fun exact_match() = assertEquals(listOf(10_000L, 20_000L), pick(track(), cand())!!.map { it.startMs })

    @Test fun duration_tolerance_is_three_seconds() {
        assertNotNull(pick(track(), cand(duration = 203.0)))
        assertNotNull(pick(track(), cand(duration = 197.0)))
        assertNull(pick(track(), cand(duration = 204.0)))
        assertNull(pick(track(), cand(duration = 196.0)))
        assertNull(pick(track(), cand(duration = null)))
    }

    @Test fun no_duration_or_artist_means_no_search() {
        assertNull(LyricsMatcher.query(track(durationMs = null)))
        assertNull(LyricsMatcher.query(track(artists = emptyArray())))
    }

    @Test fun versions_are_not_mixed_up() {
        for (other in listOf("Song (Slowed)", "Song (Remix)", "Song - Live", "Song (Sped Up)", "Song (feat. X Remix)")) {
            assertNull(other, pick(track(), cand(title = other)))
            assertNull(other, pick(track(other), cand()))
        }
        assertNotNull(pick(track("Song (Live)"), cand(title = "Song - Live")))
        assertNull(pick(track("Song (Live Video)"), cand()))
    }

    @Test fun noise_tails_are_removed() {
        for (title in listOf("Song (Official Video)", "Song [Official Music Video] [HD]", "Song - Official Audio", "Song (2011 Remaster)", "Song (Премьера клипа, 2024)")) {
            assertEquals(title, "Song", LyricsMatcher.cleanTitle(title).first)
        }
        assertEquals("Video Games", LyricsMatcher.cleanTitle("Video Games").first)
        assertEquals("Song (Part 2)", LyricsMatcher.cleanTitle("Song (Part 2)").first)
    }

    @Test fun several_artists_and_featuring() {
        assertNotNull(pick(track("Song", "A", "B"), cand(artist = "B & C")))
        assertNotNull(pick(track("Song", "A"), cand(artist = "A, B")))
        assertNotNull(pick(track("Song (feat. B)", "A"), cand(artist = "B")))
        assertNotNull(pick(track("Song", "Simon & Garfunkel"), cand(artist = "Simon & Garfunkel")))
        assertNull(pick(track("Song", "A", "B"), cand(artist = "Cover Band")))
    }

    @Test fun video_title_with_artist_prefix() {
        assertNotNull(pick(track("Artist - Song (Official Video)", "Artist"), cand()))
        assertNotNull(pick(track("Artist - Song", "SomeChannel", isVideo = true), cand()))
        assertNotNull(pick(track("Song", "Artist - Topic"), cand()))
        assertNull(pick(track("Artist - Song", "Other"), cand()))
    }

    @Test fun case_accents_and_yo() {
        assertNotNull(pick(track("Ещё Café", "Бэй"), cand(title = "еще cafe", artist = "БЭЙ")))
        assertNull(pick(track("Мой", "A"), cand(title = "Мои", artist = "A")))
    }

    @Test fun same_album_then_closest_duration_wins_and_unsynced_is_skipped() {
        val t = track().copy(album = com.volna.music.domain.model.AlbumRef("id", "Alb"))
        val other = "[00:11.00] x\n[00:12.00] y"
        assertEquals(10_000L, pick(t, cand(lrc = other, duration = 200.0), cand(album = "alb", duration = 202.0))!!.first().startMs)
        assertEquals(10_000L, pick(track(), cand(lrc = null), cand(lrc = other, duration = 202.0), cand(duration = 201.0))!!.first().startMs)
    }

    @Test fun timings_longer_than_track_are_rejected() {
        assertNull(pick(track(), cand(lrc = "[00:10.00] a\n[05:00.00] b")))
        assertNull(pick(track(), cand(lrc = "[00:00.00] a\n[00:00.00] b")))
    }
}
