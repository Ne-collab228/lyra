package com.volna.music.domain

import com.volna.music.domain.model.AlbumRef
import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class TrackFilterTest {
    private val me = ArtistRef("UC1", "Морген")
    private fun t(id: String, title: String, album: String? = null, vararg guests: String) =
        Track(id, title, listOf(me) + guests.map { ArtistRef(null, it) }, album?.let { AlbumRef(it, it) })

    private val tracks = listOf(
        t("a", "Чёрный Русский"),
        t("b", "ДУЛО", "Million Dollar: Business"),
        t("c", "Cadillac", null, "Элджей"),
        t("d", "Don't Stop (Rock-Remix)", "Ёлка"),
    )
    private val filter = TrackFilter(tracks, "МОРГЕН")
    private fun ids(q: String) = filter.filter(q).map { it.videoId }

    @Test fun caseYoSpacesAndPunctuationDoNotMatter() {
        assertEquals(listOf("a"), ids("черный"))
        assertEquals(listOf("a"), ids("  РУССКИЙ   чёрный "))
        assertEquals(listOf("d"), ids("dont rock remix"))
        assertEquals(listOf("d"), ids("remix, don't!"))
        assertEquals(listOf("d"), ids("ёлка"))
        assertEquals(listOf("d"), ids("елк"))
    }

    @Test fun albumAndGuestsAreSearchedButNotThePageArtist() {
        assertEquals(listOf("b"), ids("business дуло"))
        assertEquals(listOf("c"), ids("элджей cadi"))
        assertEquals(emptyList<String>(), ids("морген"))
        assertEquals(emptyList<String>(), ids("дуло cadillac"))
    }

    @Test fun emptyQueryKeepsTheListAsIs() {
        assertSame(tracks, filter.filter(""))
        assertSame(tracks, filter.filter("  — ,"))
    }
}
