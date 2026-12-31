package com.volna.music.data.innertube

import com.volna.music.data.innertube.parse.PageParsers
import com.volna.music.data.innertube.parse.SearchRanking
import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.ArtistSummary
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.PlaylistSummary
import com.volna.music.domain.model.Section
import com.volna.music.domain.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Порядок выдачи «Всё» на сохранённых ответах гостя (2026-12-31) и на синтетических строках. */
class SearchRankingTest {
    @Before fun silenceLog() {
        InnertubeLog.sink = { _, _, _ -> }
    }

    private fun search(fixture: String, query: String) = PageParsers.parseSearchAll(query, Fixtures.load(fixture)).sections

    private fun key(i: BrowseItem) = when (i) {
        is BrowseItem.TrackItem -> i.track.videoId
        is BrowseItem.ArtistItem -> i.artist.id
        is BrowseItem.AlbumItem -> i.album.id
        is BrowseItem.PlaylistItem -> i.playlist.id
    }

    private fun List<Section>.best() = first().items.first()
    private fun List<Section>.shelf(title: String) = firstOrNull { it.title == title }?.items.orEmpty()
    private fun List<Section>.keys(title: String) = shelf(title).map(::key)

    private val morgen = "UCK0E138ftvcNWus81A4zQ2A"
    private val dulo = "hhKW8ldGzH8"

    private val fixtures = mapOf(
        "search_morgenshtern.json" to "моргенштерн",
        "search_dulo.json" to "дуло",
        "search_morgenshtern_dulo.json" to "моргенштерн дуло",
        "search_typo.json" to "моргенштрен дуло",
        "search_blessed_up.json" to "blessed up",
        "search_blinding_lights.json" to "blinding lights",
        "search_dulo_slowed.json" to "дуло slowed",
    )

    @Test fun nothingIsLostAndNothingIsDoubled() {
        for ((fixture, query) in fixtures) {
            val before = PageParsers.parseSearch(Fixtures.load(fixture)).sections.flatMap { it.items }.map(::key)
            val after = search(fixture, query).flatMap { it.items }.map(::key)
            assertEquals(fixture, before.toSet(), after.toSet() intersect before.toSet())
            assertEquals("$fixture: повторы", after.size, after.toSet().size)
        }
    }

    @Test fun profilesAndPodcastsGoToTheLastShelf() {
        for ((fixture, query) in fixtures) {
            val sections = search(fixture, query)
            val junk = sections.filter { it.title != SearchRanking.JUNK_TITLE }.flatMap { it.items }
            assertTrue(fixture, junk.none { it is BrowseItem.ArtistItem && it.artist.subtitle.orEmpty().startsWith("Профиль") })
            assertTrue(fixture, junk.none { it is BrowseItem.PlaylistItem && it.playlist.id.startsWith("MPSP") })
            assertTrue(fixture, junk.none { it is BrowseItem.TrackItem && it.track.videoId in setOf("1GwQ6WSsdqw", "svueO_DfaL4", "3q9FdET2K8E") })
            assertTrue(fixture, sections.indexOfFirst { it.title == SearchRanking.JUNK_TITLE }.let { it == -1 || it == sections.lastIndex })
        }
        val tail = search("search_morgenshtern_dulo.json", "моргенштерн дуло").last()
        assertEquals(SearchRanking.JUNK_TITLE, tail.title)
        assertTrue(tail.items.any { (it as? BrowseItem.ArtistItem)?.artist?.name == "luko" })
    }

    @Test fun askedPodcastsAndProfilesStayOnTop() {
        val podcasts = search("search_morgenshtern_dulo.json", "моргенштерн подкаст")
        assertTrue(podcasts.indexOfFirst { it.title == SearchRanking.PODCASTS_TITLE } in 1..2)
        val profile = search("search_morgenshtern_dulo.json", "luko_gg")
        assertEquals("luko", (profile.shelf(SearchRanking.PROFILES_TITLE).single() as BrowseItem.ArtistItem).artist.name)
    }

    @Test fun songReplacesRemixClipAsBestResultAndArtistFollows() {
        for ((fixture, query) in listOf(
            "search_dulo.json" to "дуло", "search_morgenshtern_dulo.json" to "моргенштерн дуло", "search_typo.json" to "моргенштрен дуло",
        )) {
            val s = search(fixture, query)
            assertEquals(fixture, dulo, key(s.best()))
            assertEquals(fixture, SearchRanking.ARTIST_TITLE, s[1].title)
            assertEquals(fixture, listOf(morgen), s[1].items.map(::key))
            // прежний лучший результат не потерян и стоит первым среди видео
            assertEquals(fixture, "zJODMh2cULg", s.keys("Видео").first())
            // песни артиста остаются над чужими видео, как у YouTube
            assertTrue(fixture, s.indexOfFirst { it.title == "Песни" } < s.indexOfFirst { it.title == "Видео" })
        }
    }

    @Test fun namesakeThatNobodyPlaysIsNotLifted() {
        // «Дуло» с 38 прослушиваниями остаётся на месте YouTube, а не встаёт над песнями артиста
        val songs = search("search_dulo.json", "дуло").keys("Песни")
        assertTrue(songs.toString(), songs.indexOf("P3FUA45D8-E") > songs.indexOf("b6nPDcwKpEE"))
    }

    @Test fun slowedReuploadGoesDownUnlessAsked() {
        val plain = search("search_morgenshtern_dulo.json", "моргенштерн дуло")
        val videos = plain.keys("Видео")
        assertTrue("перезалив ниже клипов артиста", videos.indexOf("qbVugUxRWVY") > videos.indexOf("wDsU4H2w48k"))
        assertEquals("переделка в самом низу полки", "qbVugUxRWVY", videos.last())
        assertTrue(plain.first().items.none { key(it) == "qbVugUxRWVY" })

        val asked = search("search_dulo_slowed.json", "дуло slowed")
        assertEquals("qbVugUxRWVY", key(asked.best()))
        assertEquals(listOf(morgen), asked[1].items.map(::key))
        assertEquals("искали slowed: такие записи выше самой песни", "Видео", asked[2].title)
        assertTrue("slowed" in (asked[2].items.first() as BrowseItem.TrackItem).track.title.lowercase())
    }

    @Test fun latinQueryKeepsTheSongAndHoistsItsArtist() {
        val s = search("search_blinding_lights.json", "blinding lights")
        assertEquals("J7p4bzqLvCw", key(s.best()))
        assertEquals("The Weeknd", (s[1].items.single() as BrowseItem.ArtistItem).artist.name)
        val videos = s.keys("Видео") + s.first().items.map(::key)
        assertTrue(videos.indexOf("iDVKMdnvgl8") == -1 || videos.indexOf("iDVKMdnvgl8") > videos.indexOf("JaOgQQKG_Ls"))
    }

    @Test fun artistQueryKeepsTheCardAndPutsSongsAboveUserPlaylists() {
        val s = search("search_morgenshtern.json", "моргенштерн")
        assertEquals(morgen, key(s.best()))
        assertNull(s.firstOrNull { it.title == SearchRanking.ARTIST_TITLE })
        val titles = s.map { it.title }
        assertTrue(titles.toString(), titles.indexOf("Песни") < titles.indexOf("Плейлисты"))
    }

    @Test fun tinyNamesakeChannelsAreNotHoisted() {
        val s = search("search_blessed_up.json", "blessed up")
        assertNull(s.firstOrNull { it.title == SearchRanking.ARTIST_TITLE })
        assertEquals("MPREb_ySl9W4MPN6o", key(s.best()))
    }

    private fun track(id: String, title: String, artist: ArtistRef, video: Boolean = false) =
        BrowseItem.TrackItem(Track(id, title, listOf(artist), isVideo = video))

    @Test fun artistCardIsBuiltFromTopSongsWhenThereIsNoArtistRow() {
        val artist = ArtistRef("UCx", "Кто-то")
        val card = Section("Лучший результат", null, listOf(track("a", "Песня", artist)))
        val rows = listOf(Section("", null, listOf(track("b", "Песня (Live)", artist))))
        val kinds = mapOf("a" to "MUSIC_VIDEO_TYPE_ATV", "b" to "MUSIC_VIDEO_TYPE_ATV")
        val out = SearchRanking.arrange("песня", listOf(card) + rows, kinds, hasCard = true)
        assertEquals(BrowseItem.ArtistItem(ArtistSummary("UCx", "Кто-то", null, "Исполнитель")), out[1].items.single())

        // у лучших песен разные артисты или нет ссылки — ничего не выдумываем
        val other = listOf(Section("", null, listOf(track("b", "Песня", ArtistRef("UCy", "Другой")))))
        assertNull(SearchRanking.arrange("песня", listOf(card) + other, kinds, hasCard = true).firstOrNull { it.title == SearchRanking.ARTIST_TITLE })
        val unlinked = Section("Лучший результат", null, listOf(track("a", "Песня", ArtistRef(null, "Канал"))))
        assertNull(SearchRanking.arrange("песня", listOf(unlinked), kinds, hasCard = true).firstOrNull { it.title == SearchRanking.ARTIST_TITLE })
    }

    @Test fun namedShelvesOfSignedInResponseKeepTheirPlaces() {
        val a = ArtistRef("UCa", "Артист")
        val profile = BrowseItem.ArtistItem(ArtistSummary("UCp", "Некто", subtitle = "Профиль • @nekto"))
        val sections = listOf(
            Section("Видео", null, listOf(track("v1", "Артист - Трек (slowed)", ArtistRef("UCc", "Канал"), video = true), track("v2", "Трек", a, video = true))),
            Section("Профили", null, listOf(profile)),
            Section("Подкасты", null, listOf(BrowseItem.PlaylistItem(PlaylistSummary("MPSPPL1", "Шоу")))),
        )
        val kinds = mapOf("v1" to "MUSIC_VIDEO_TYPE_UGC", "v2" to "MUSIC_VIDEO_TYPE_OMV")
        val out = SearchRanking.arrange("трек", sections, kinds, hasCard = false)
        assertEquals(listOf("Видео", SearchRanking.JUNK_TITLE), out.map { it.title }.filter { it != SearchRanking.ARTIST_TITLE })
        assertEquals(listOf("v2", "v1"), out.keys("Видео"))
        assertEquals(listOf("UCp", "MPSPPL1"), out.keys(SearchRanking.JUNK_TITLE))
    }

    @Test fun shelfThatBecameTheTopCardHasNoRowsLeft() {
        val only = listOf<BrowseItem>(track("a", "Песня", ArtistRef("UCx", "Кто-то")))
        assertEquals(emptyList<BrowseItem>(), com.volna.music.ui.screens.search.shelfRows(0, true, only))
        assertEquals(only, com.volna.music.ui.screens.search.shelfRows(0, false, only))
        assertEquals(only, com.volna.music.ui.screens.search.shelfRows(1, true, only))
    }

    @Test fun namedAndUnnamedVideosGoUnderOneTitle() {
        val a = ArtistRef("UCa", "Артист")
        val sections = listOf(
            Section("Видео", null, listOf(track("v1", "Трек", a, video = true))),
            Section("", null, listOf(track("v2", "Трек два", a, video = true))),
        )
        val kinds = mapOf("v1" to "MUSIC_VIDEO_TYPE_OMV", "v2" to "MUSIC_VIDEO_TYPE_OMV")
        val out = SearchRanking.arrange("трек", sections, kinds, hasCard = false)
        assertEquals(1, out.count { it.title == "Видео" })
        assertEquals(listOf("v1", "v2"), out.keys("Видео"))
    }

    @Test fun cyrillicMatchesLatinAndOneTypoIsForgiven() {
        assertEquals(SearchRanking.canon("моргенштерн"), SearchRanking.canon("morgenshtern"))
        assertEquals(SearchRanking.canon("элджей"), SearchRanking.canon("eldzhey"))
    }
}
