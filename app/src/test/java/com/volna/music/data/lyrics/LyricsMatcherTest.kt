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

    private fun lrcAt(first: Double, text: String = "one") =
        "[00:%05.2f] $text\n[00:%05.2f] $text\n[00:40.00] $text".format(java.util.Locale.ROOT, first, first + 3)

    private val drumless = "[00:00.28] a\n[00:00.60] b\n[00:00.90] c\n[00:01.10] d\n[00:20.00] e"

    @Test fun outlier_first_line_is_dropped_by_consensus() {
        val t = track().copy(album = com.volna.music.domain.model.AlbumRef("id", "Alb"))
        val lines = pick(
            t, cand(album = "Alb", lrc = lrcAt(1.0)), cand(lrc = lrcAt(14.3), duration = 201.0),
            cand(lrc = lrcAt(14.35), duration = 202.0), cand(lrc = lrcAt(14.8), duration = 202.0),
        )
        assertEquals(14_300L, lines!!.first().startMs)
    }

    @Test fun burst_of_lines_at_the_start_is_broken_even_without_consensus() {
        assertNull(pick(track(), cand(lrc = drumless)))
        assertEquals(14_300L, pick(track(), cand(lrc = drumless), cand(lrc = lrcAt(14.3), duration = 202.0))!!.first().startMs)
    }

    @Test fun two_disagreeing_candidates_are_not_both_rejected() =
        assertEquals(5_000L, pick(track(), cand(lrc = lrcAt(5.0)), cand(lrc = lrcAt(15.0), duration = 201.0))!!.first().startMs)

    @Test fun cyrillic_title_prefers_cyrillic_lyrics_over_album_match() {
        val t = track("Звезда", "Кино").copy(album = com.volna.music.domain.model.AlbumRef("id", "Alb"))
        val lines = pick(
            t, cand("Звезда", "Кино", album = "Alb", lrc = lrcAt(10.0, "Beliy sneg")),
            cand("Звезда", "Кино", duration = 201.0, lrc = lrcAt(10.0, "Белый снег")),
        )
        assertEquals("Белый снег", lines!!.first().text)
    }

    @Test fun new_noise_tails() {
        for (title in listOf("Song (Премьера трека)", "Song (Mood Video)", "Song (prod. by X)", "Song [Prod. Y]", "Song prod. by X", "Song feat X")) {
            assertEquals(title, "Song", LyricsMatcher.cleanTitle(title).first)
        }
        assertNotNull(pick(track("Song feat B", "A"), cand(artist = "B")))
        assertNotNull(pick(track("Song", "Artist - Топик"), cand()))
        assertNotNull(pick(track("Song", "Artist - Тема"), cand()))
    }
}
