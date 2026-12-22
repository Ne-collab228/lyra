package com.volna.music.data.innertube

import com.volna.music.data.innertube.parse.PageParsers
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.SearchFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Парсеры на РЕАЛЬНЫХ ответах гостя (WEB_REMIX, hl=ru, 2026-12-11), сохранённых в test/resources/innertube.
 * Фикстуры урезаны: длинные списки обрезаны до 8 элементов, служебные поля удалены.
 */
class ParsersFixtureTest {
    @Before fun silenceLog() {
        InnertubeLog.sink = { _, _, _ -> }
    }

    /** Тексты YouTube содержат неразрывные пробелы (U+00A0/U+202F) — сравниваем с обычными. */
    private fun String?.n() = this?.replace('\u00a0', ' ')?.replace('\u202f', ' ')

    private fun tracks(items: List<BrowseItem>) = items.filterIsInstance<BrowseItem.TrackItem>().map { it.track }

    @Test fun search_all_flat_guest_results_are_regrouped_with_top_result_first() {
        val r = PageParsers.parseSearch(Fixtures.load("search_all.json"))
        assertTrue("есть полки", r.sections.isNotEmpty())
        val first = r.sections.first()
        assertEquals("Лучший результат", first.title)
        val top = (first.items.first() as BrowseItem.TrackItem).track
        assertEquals("FGBhQbmPwH8", top.videoId)
        assertEquals("One More Time", top.title)
        assertEquals("Daft Punk", top.artists.single().name)
        assertEquals("UCRr1xG_2WIDs18a6cIiCxeA", top.artists.single().id)
        assertTrue(top.isVideo)
        val titles = r.sections.map { it.title }
        assertTrue(titles.toString(), "Видео" in titles)
        assertTrue(titles.toString(), "Исполнители" in titles)
        val artist = r.sections.first { it.title == "Исполнители" }.items.first() as BrowseItem.ArtistItem
        assertEquals("Daft Punk", artist.artist.name)
        assertTrue(artist.artist.subtitle!!.contains("слушателей"))
        // подкасты (MPSP…) попадают в плейлисты
        val pl = r.sections.firstOrNull { it.title == "Плейлисты" }
        assertNotNull(pl)
        assertTrue((pl!!.items.first() as BrowseItem.PlaylistItem).playlist.id.startsWith("MPSP"))
    }

    @Test fun search_top_result_heading_appears_once() {
        val r = PageParsers.parseSearch(Fixtures.load("search_all.json"))
        // название «Лучший результат» только у первой карточки, а экран не повторяет заголовок над ней
        assertEquals(1, r.sections.count { it.title == "Лучший результат" })
        assertEquals("Лучший результат", r.sections.first().title)
        assertFalse(com.volna.music.ui.screens.search.showSectionHeader(0, true, r.sections.first().title))
        assertTrue(com.volna.music.ui.screens.search.showSectionHeader(1, true, r.sections[1].title))
        assertTrue(com.volna.music.ui.screens.search.showSectionHeader(0, false, "Песни"))
    }

    @Test fun search_chips_come_from_response_not_hardcoded() {
        val chips = PageParsers.parseSearchChips(Fixtures.load("search_all.json"))
        assertEquals("EgWKAQIQAWoIEAQQBRAVEBE%3D", chips[SearchFilter.VIDEOS])
        assertEquals("EgWKAQIgAWoIEAQQBRAVEBE%3D", chips[SearchFilter.ARTISTS])
        // у гостя нет чипов песен/альбомов
        assertNull(chips[SearchFilter.SONGS])
        assertNull(chips[SearchFilter.ALBUMS])
    }

    @Test fun search_filter_videos_has_durations_and_continuation() {
        val r = PageParsers.parseSearch(Fixtures.load("search_videos.json"))
        val vids = tracks(r.sections.flatMap { it.items })
        assertTrue(vids.size >= 5)
        assertTrue(vids.all { it.isVideo })
        assertEquals("Voyager", vids.first().title)
        assertEquals(228_000L, vids.first().durationMs)
        assertNotNull("токен продолжения", r.continuation)
    }

    @Test fun search_filter_artists() {
        val r = PageParsers.parseSearch(Fixtures.load("search_artists.json"))
        val artists = r.sections.flatMap { it.items }.filterIsInstance<BrowseItem.ArtistItem>().map { it.artist }
        assertTrue(artists.size >= 3)
        assertEquals("Daft Punk", artists.first().name)
        // обложка максимального размера (googleusercontent переписывается на w1200)
        assertTrue(artists.first().thumbnailUrl!!.contains("w1200-h1200"))
    }

    @Test fun suggestions() {
        val s = PageParsers.parseSuggestions(Fixtures.load("suggestions.json"))
        assertEquals("daft punk", s.first())
        assertTrue(s.size >= 5)
        assertEquals(s.size, s.distinct().size)
    }

    @Test fun radio_queue_tracks_and_continuation() {
        val page = PageParsers.parseQueue(Fixtures.load("next_radio.json"))
        assertTrue(page.items.size >= 5)
        val first = page.items.first()
        assertEquals("FGBhQbmPwH8", first.videoId)
        assertEquals(322_000L, first.durationMs)
        assertEquals("Daft Punk", first.artists.first().name)
        assertNotNull(first.setVideoId)
        assertNotNull(first.thumbnailUrl)
        assertNotNull(page.continuation)
        val next = PageParsers.parseQueue(Fixtures.load("next_radio_continuation.json"))
        assertTrue(next.items.isNotEmpty())
        assertFalse(next.items.any { it.videoId == first.videoId })
    }

    @Test fun watch_tabs_lyrics_and_related() {
        val tabs = PageParsers.parseWatchTabs(Fixtures.load("next_radio.json"))
        assertEquals("MPLYt_FY0XZwCKdnl", tabs.lyricsBrowseId)
        assertEquals("MPTRt_FY0XZwCKdnl", tabs.relatedBrowseId)
    }

    @Test fun lyrics_plain_text_normalized() {
        val l = PageParsers.parseLyrics(Fixtures.load("lyrics.json"))!!
        assertTrue(l.text.startsWith("One more time\nOne more time"))
        assertFalse(l.text.contains('\r'))
        assertEquals("LyricFind", l.source)
        assertNull(l.synced)
    }

    @Test fun related_empty_section_is_empty_list() {
        assertTrue(PageParsers.pageSections(Fixtures.load("related.json")).isEmpty())
    }

    @Test fun single_track_from_next() {
        val tr = PageParsers.parseQueue(Fixtures.load("next_track.json")).items.single()
        assertEquals("FGBhQbmPwH8", tr.videoId)
        assertEquals("One More Time", tr.title)
    }

    @Test fun home_guest_shelves() {
        val page = PageParsers.parseHome(Fixtures.load("home.json"))
        assertEquals(1, page.items.size)
        assertEquals("Рекомендованные подкасты", page.items.first().title)
        assertTrue(page.items.first().items.all { it is BrowseItem.PlaylistItem })
        assertNull(page.continuation)
    }

    @Test fun charts_shelves_artists_and_playlists() {
        val sections = PageParsers.pageSections(Fixtures.load("charts.json"))
        val titles = sections.map { it.title }
        assertTrue(titles.toString(), "Топ исполнителей" in titles)
        val artists = sections.first { it.title == "Топ исполнителей" }.items
        assertTrue(artists.all { it is BrowseItem.ArtistItem })
        assertTrue((artists.first() as BrowseItem.ArtistItem).artist.id.startsWith("UC"))
        val pl = sections.first { it.title == "Хит-парады видео" }.items.first() as BrowseItem.PlaylistItem
        // VLPL… → PL…
        assertTrue(pl.playlist.id.startsWith("PL") || pl.playlist.id.startsWith("OLAK"))
    }

    @Test fun new_releases_has_video_shelf_with_more_endpoint() {
        val sections = PageParsers.pageSections(Fixtures.load("new_releases.json"))
        val vids = sections.first { it.title == "Видеоклипы" }
        assertEquals("FEmusic_new_releases_videos", vids.more!!.browseId)
        assertTrue(tracks(vids.items).all { it.isVideo && it.artists.isNotEmpty() })
    }

    @Test fun artist_guest_page_header_and_shelves() {
        val a = PageParsers.parseArtist("UCR28YDxjDE3ogQROaNdnRbQ", Fixtures.load("artist.json"))
        assertEquals("YoungBoy Never Broke Again", a.name)
        assertEquals("15,9 млн", a.subscribersText.n())
        assertEquals("RDEMPjEJOdh8sWTmn927RzEQhQ", a.radioPlaylistId)
        assertEquals("RDAOPjEJOdh8sWTmn927RzEQhQ", a.shufflePlaylistId)
        assertTrue(a.description!!.startsWith("Ке́нтрелл"))
        assertFalse(a.isSubscribed)
        assertNotNull(a.thumbnailUrl)
        val titles = a.sections.map { it.title }
        assertEquals(listOf("Видео", "Живые выступления"), titles.take(2))
        // «Ещё» у полки с видео — страница плейлиста
        assertTrue(a.sections.first().more!!.browseId.startsWith("VLOLAK"))
        // у элементов полки артист подставлен из страницы, если его нет в подзаголовке
        assertTrue(tracks(a.sections.first().items).all { it.artists.isNotEmpty() })
    }

    @Test fun playlist_page_tracks_header_and_ids() {
        val p = PageParsers.parsePlaylist("VLPL4fGSI1pDJn6jXS_Tv_N9B8Z0HTRVJE0m", Fixtures.load("playlist.json"))
        assertEquals("PL4fGSI1pDJn6jXS_Tv_N9B8Z0HTRVJE0m", p.id)
        assertEquals("Южная Корея – 100 лучших композиций", p.title.n())
        assertEquals("Хит-парады YouTube", p.author)
        assertEquals("100 треков", p.trackCountText.n())
        assertEquals(8, p.tracks.size)
        val t = p.tracks.first()
        assertEquals("GxChUrrY4bc", t.videoId)
        assertNotNull(t.setVideoId)
        assertEquals(205_000L, t.durationMs)
        assertFalse(p.isEditable)
    }

    @Test fun playlist_small_full() {
        val p = PageParsers.parsePlaylist("OLAK5uy_kNWGJvgWVqlt5LsFDL9Sdluly4M8TvGkM", Fixtures.load("playlist_small.json"))
        assertEquals(8, p.tracks.size)
        assertEquals("США – 20 трендовых клипов", p.title.n())
    }

    @Test fun liked_for_guest_yields_empty_page_without_crash() {
        val page = PageParsers.parseTrackPage(Fixtures.load("liked_guest.json"))
        assertTrue(page.items.isEmpty())
        assertNull(page.continuation)
    }
}
