package com.volna.music.data.innertube

import com.volna.music.data.innertube.parse.PageParsers
import com.volna.music.data.innertube.parse.isDate
import com.volna.music.data.innertube.parse.isStats
import com.volna.music.data.innertube.parse.parseSubtitle
import com.volna.music.domain.model.AlbumRef
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.Track
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Артист у трека: на сохранённых ответах гостя (2026-12-31, урезаны, без служебных полей) и на строках из них. */
class SearchArtistsTest {
    @Before fun silenceLog() {
        InnertubeLog.sink = { _, _, _ -> }
    }

    private fun tracks(name: String): List<Track> =
        PageParsers.parseSearch(Fixtures.load(name)).sections.flatMap { it.items }.mapNotNull { (it as? BrowseItem.TrackItem)?.track }

    private fun run(text: String, pageType: String? = null, id: String? = null): JsonElement = JsonObject(
        buildMap {
            put("text", JsonPrimitive(text))
            if (id != null) put(
                "navigationEndpoint",
                JsonObject(mapOf("browseEndpoint" to JsonObject(mapOf(
                    "browseId" to JsonPrimitive(id),
                    "browseEndpointContextSupportedConfigs" to JsonObject(mapOf(
                        "browseEndpointContextMusicConfig" to JsonObject(mapOf("pageType" to JsonPrimitive(pageType))),
                    )),
                )))),
            )
        },
    )

    private val dot get() = run(" • ")
    private fun subtitle(vararg runs: JsonElement) = parseSubtitle(runs.toList())
    private fun names(vararg runs: JsonElement) = subtitle(*runs).artists.map { it.name }

    @Test fun songsUnderArtistCardGetHisName() {
        // строки под карточкой артиста приходят как «Композиция • 2:58», без артиста
        val byId = tracks("search_morgenshtern.json").associateBy { it.videoId }
        for (id in listOf("cUaebb6zKbU", "T9F8bSasM04", "CJw2N34Y9x4")) {
            val t = byId.getValue(id)
            assertEquals(t.title, "MORGENSHTERN", t.artistsText)
            assertEquals("UCK0E138ftvcNWus81A4zQ2A", t.artists.single().id)
        }
        assertEquals(99_000L + 79_000L, byId.getValue("cUaebb6zKbU").durationMs)
    }

    @Test fun podcastDateNeverBecomesArtist() {
        for (name in listOf("search_morgenshtern.json", "search_morgenshtern_dulo.json", "search_blessed_up.json", "search_typo.json")) {
            for (t in tracks(name)) assertTrue("$name ${t.title}: ${t.artistsText}", t.artists.none { isDate(it.name) })
        }
        val episode = tracks("search_morgenshtern_dulo.json").first { it.videoId == "1GwQ6WSsdqw" }
        assertEquals("РАЗБОР", episode.artistsText)
        assertNull(episode.artists.single().id)
    }

    @Test fun albumOfArtistWithoutPageKeepsHisName() {
        val album = PageParsers.parseAlbum("MPREb_ySl9W4MPN6o", Fixtures.load("album_unlinked_artist.json"))
        assertEquals("MC ETERNA и da highest", album.artists.single().name)
        assertTrue(album.tracks.any { it.videoId == "dZslUrHFI5g" })
        for (t in album.tracks) assertEquals(t.title, "MC ETERNA и da highest", t.artistsText)
    }

    @Test fun unlinkedArtistIsNotEatenAsTypeInQueueByline() {
        // очередь, радио и `next`: «Имя • Альбом • год» без ссылки на имя
        val s = subtitle(run("MC ETERNA и da highest"), dot, run("BLESSED UP!", "MUSIC_PAGE_TYPE_ALBUM", "MPREb_x"), dot, run("2026"))
        assertEquals(listOf("MC ETERNA и da highest"), s.artists.map { it.name })
        assertEquals(AlbumRef("MPREb_x", "BLESSED UP!"), s.album)
        assertEquals("2026", s.year)
        assertEquals(listOf("Sakura"), names(run("Sakura"), dot, run("1,2 млн просмотров"), dot, run("12 тыс. отметок «Нравится»")))
        assertEquals(listOf("Имя"), names(run("Имя"), dot, run("641 тыс. воспроизведений"), dot, run("2:10")))
    }

    @Test fun serviceWordsDatesAndCountersAreNotArtists() {
        assertEquals(listOf("БИОЛОГИЯ"), names(run("Композиция"), dot, run("БИОЛОГИЯ")))
        assertEquals(emptyList<String>(), names(run("Композиция"), dot, run("2:58")))
        assertEquals(listOf("Шоу"), names(run("Выпуск"), dot, run("3 февр. 2025 г."), dot, run("Шоу")))
        assertEquals(listOf("Шоу"), names(run("Выпуск"), dot, run("21 апр."), dot, run("Шоу")))
        // незнакомый тип перед именем по-прежнему отбрасывается
        assertEquals(listOf("Автор"), names(run("Аудиокнига"), dot, run("Автор"), dot, run("2:10:00")))
        for (d in listOf("9 мар.", "12\u00a0апр. 2024 г.", "Feb 3, 2025", "3 дня назад", "вчера")) assertTrue(d, isDate(d))
        for (d in listOf("Май", "25/17", "4 позиции Бруно", "Сентябрь")) assertFalse(d, isDate(d))
        // счётчик всегда с числом: имя со словом «plays» остаётся артистом
        assertFalse(isStats("The Plays"))
        assertFalse(isStats("Interviews, Top 10 Picks"))
        assertTrue(isStats("12 млн прослушиваний"))
        assertEquals(listOf("The Plays"), names(run("Песня"), dot, run("The Plays")))
    }
}
