package com.volna.music.data.innertube

import com.volna.music.data.innertube.parse.ItemParser
import com.volna.music.domain.model.displayNames
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** Все артисты трека сохраняются (с browseId, а без ссылки — по имени). */
class ArtistsParsingTest {
    @Before fun silenceLog() { InnertubeLog.sink = { _, _, _ -> } }

    private fun run(text: String, id: String? = null) =
        if (id == null) """{"text":"$text"}"""
        else """{"text":"$text","navigationEndpoint":{"browseEndpoint":{"browseId":"$id","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ARTIST"}}}}}"""

    private fun album(text: String, id: String) =
        """{"text":"$text","navigationEndpoint":{"browseEndpoint":{"browseId":"$id","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ALBUM"}}}}}"""

    private fun panel(vararg runs: String) = Json.parseToJsonElement(
        """{"videoId":"v1","title":{"runs":[{"text":"T"}]},"longBylineText":{"runs":[${runs.joinToString(",")}]},"lengthText":{"runs":[{"text":"3:00"}]}}"""
    )

    private fun parse(vararg runs: String) = ItemParser.parsePanelVideo(panel(*runs))!!

    @Test fun threeLinkedArtistsWithAmpersand() {
        val t = parse(run("Артист1", "UC1"), run(", "), run("Артист2", "UC2"), run(" & "), run("Артист3", "UC3"),
            run(" • "), album("Альбом", "MPREb_x"), run(" • "), run("2020"))
        assertEquals(listOf("UC1", "UC2", "UC3"), t.artists.map { it.id })
        assertEquals(listOf("Артист1", "Артист2", "Артист3"), t.artists.map { it.name })
        assertEquals("MPREb_x", t.album!!.id)
        assertEquals("Артист1, Артист2 и Артист3", t.artistsDisplay)
    }

    @Test fun featSeparatorIsNotAnArtist() {
        val t = parse(run("Главный", "UC1"), run(" feat. "), run("Гость", "UC2"), run(" • "), album("Alb", "MPREb_x"))
        assertEquals(listOf("Главный", "Гость"), t.artists.map { it.name })
        assertEquals(listOf("UC1", "UC2"), t.artists.map { it.id })
    }

    @Test fun artistWithoutLinkKeptByName() {
        val t = parse(run("Первый", "UC1"), run(" & "), run("Без ссылки"), run(" • "), album("Alb", "MPREb_x"))
        assertEquals(listOf("Первый" to "UC1", "Без ссылки" to null), t.artists.map { it.name to it.id })
    }

    @Test fun unlinkedRunWithFeatPrefixAndList() {
        val t = parse(run("Первый", "UC1"), run(" feat. Второй, Третий & Четвёртый"), run(" • "), album("Alb", "MPREb_x"))
        assertEquals(listOf("Первый", "Второй", "Третий", "Четвёртый"), t.artists.map { it.name })
    }

    @Test fun plainTextWithoutAnyLinksIsSplitOnCommas() {
        val t = parse(run("Артист1, Артист2 & Артист3"))
        assertEquals(listOf("Артист1", "Артист2", "Артист3"), t.artists.map { it.name })
        assertEquals(listOf(null, null, null), t.artists.map { it.id })
    }

    @Test fun plainAmpersandNameIsKeptWhole() {
        val t = parse(run("Simon & Garfunkel"))
        assertEquals(listOf("Simon & Garfunkel"), t.artists.map { it.name })
    }

    @Test fun displayNames() {
        assertEquals("", emptyList<com.volna.music.domain.model.ArtistRef>().displayNames())
        assertEquals("А и Б", listOf(com.volna.music.domain.model.ArtistRef("1", "А"), com.volna.music.domain.model.ArtistRef("2", "Б")).displayNames())
    }

    private fun names(vararg runs: String) = parse(*runs, run(" • "), album("Alb", "MPREb_x")).artists.map { it.name }

    @Test fun ampersandNameWithoutLinkStaysOneArtist() {
        assertEquals(listOf("Hall & Oates"), names(run("Hall & Oates")))
        assertEquals(listOf("Simon & Garfunkel"), names(run("Simon & Garfunkel")))
    }

    @Test fun listWithAmpersandSplitsAfterComma() {
        assertEquals(listOf("A", "B", "C"), names(run("A, B & C")))
    }

    @Test fun artistsNamedLikeSeparatorsAreKept() {
        assertEquals(listOf("X"), names(run("X")))
        assertEquals(listOf("A", "X"), names(run("A, X")))
        assertEquals(listOf("Главный", "With", "Ft"), names(run("Главный", "UC1"), run(" & "), run("With"), run(" , "), run("Ft")))
        assertEquals(listOf("Главный", "X"), names(run("Главный", "UC1"), run(" x "), run("X")))
    }

    @Test fun unlinkedAmpersandNameBesideLinkedArtist() {
        assertEquals(listOf("Первый", "Hall & Oates"), names(run("Первый", "UC1"), run(" & "), run("Hall & Oates")))
    }
}
