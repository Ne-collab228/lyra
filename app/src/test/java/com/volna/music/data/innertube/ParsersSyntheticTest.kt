package com.volna.music.data.innertube

import com.volna.music.data.innertube.parse.PageParsers
import com.volna.music.data.innertube.parse.ShelfParser
import com.volna.music.domain.model.LikeStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Парсеры на СИНТЕТИЧЕСКИХ фикстурах (synthetic_*.json): структура взята из ytmusicapi/Metrolist, потому что
 * ответы, требующие входа (и альбомы), из контейнера-гостя получить нельзя.
 * НЕ ПРОВЕРЕНО НА ЖИВОМ АККАУНТЕ.
 */
class ParsersSyntheticTest {
    @Before fun silenceLog() {
        InnertubeLog.sink = { _, _, _ -> }
    }

    @Test fun album_header_tracks_and_defaults() {
        val a = PageParsers.parseAlbum("MPREb_9nqEki4ZDpp", Fixtures.load("synthetic_album.json"))
        assertEquals("Random Access Memories", a.title)
        assertEquals("Альбом", a.type)
        assertEquals("2013", a.year)
        assertEquals("Daft Punk", a.artists.single().name)
        assertEquals("UCRr1xG_2WIDs18a6cIiCxeA", a.artists.single().id)
        assertEquals("OLAK5uy_albumPlaylist", a.playlistId)
        assertTrue(a.isLiked)
        assertTrue(a.thumbnailUrl!!.contains("w544-h544") || a.thumbnailUrl!!.contains("w1200-h1200"))
        assertEquals(3, a.tracks.size)
        // у строк альбома нет обложки и ссылки на альбом — подставляются из заголовка
        assertEquals(a.thumbnailUrl, a.tracks[0].thumbnailUrl)
        assertEquals("MPREb_9nqEki4ZDpp", a.tracks[0].album!!.id)
        assertEquals(274_000L, a.tracks[0].durationMs)
        assertTrue(a.tracks[1].isExplicit)
        assertFalse(a.tracks[0].isVideo)
        assertEquals(LikeStatus.LIKE, a.tracks[2].likeStatus)
        assertEquals(LikeStatus.NONE, a.tracks[0].likeStatus)
    }

    @Test fun liked_page_with_continuation_item() {
        val p = PageParsers.parseTrackPage(Fixtures.load("synthetic_liked.json"), LikeStatus.LIKE)
        assertEquals(listOf("lk1", "lk2"), p.items.map { it.videoId })
        assertEquals("LIKED_TOKEN_1", p.continuation)
        val t = p.items[0]
        assertEquals("SV1", t.setVideoId)
        assertEquals("Album One", t.album!!.title)
        assertEquals("MPREb_one", t.album!!.id)
        assertEquals("Artist A", t.artistsText)
        assertEquals(195_000L, t.durationMs)
        assertEquals(LikeStatus.LIKE, t.likeStatus)
        assertTrue(p.items[1].isExplicit)
    }

    @Test fun liked_continuation_new_and_legacy_formats() {
        val n = PageParsers.parseTrackPage(Fixtures.load("synthetic_liked_continuation.json"), LikeStatus.LIKE)
        assertEquals(listOf("lk3"), n.items.map { it.videoId })
        assertNull(n.continuation)
        val l = PageParsers.parseTrackPage(Fixtures.load("synthetic_liked_continuation_legacy.json"), LikeStatus.LIKE)
        assertEquals(listOf("lk4"), l.items.map { it.videoId })
        assertEquals("LEGACY_TOKEN_2", l.continuation)
    }

    @Test fun history_sections_by_day() {
        val s = PageParsers.pageSections(Fixtures.load("synthetic_history.json"))
        assertEquals(listOf("Сегодня", "Вчера"), s.map { it.title })
        assertEquals(2, s[1].items.size)
    }

    @Test fun library_playlists_skip_new_playlist_tile() {
        val root = Fixtures.load("synthetic_library_playlists.json")
        val pls = PageParsers.libraryPlaylists(root)
        assertEquals(listOf("PLmine0000000000000001", "PLmine0000000000000002"), pls.map { it.id })
        assertEquals("LIB_PL_TOKEN", ShelfParser.responseContinuation(root))
        val more = PageParsers.libraryPlaylists(Fixtures.load("synthetic_library_playlists_continuation.json"))
        assertEquals(listOf("PLmine0000000000000003"), more.map { it.id })
    }

    @Test fun library_albums() {
        val al = PageParsers.libraryAlbums(Fixtures.load("synthetic_library_albums.json"))
        assertEquals(2, al.size)
        assertEquals("MPREb_9nqEki4ZDpp", al[0].id)
        assertEquals("Альбом", al[0].type)
        assertEquals("2013", al[0].year)
        assertEquals("Daft Punk", al[0].artists.single().name)
        assertEquals("Сингл", al[1].type)
    }

    @Test fun library_artists() {
        val ar = PageParsers.libraryArtists(Fixtures.load("synthetic_library_artists.json"))
        assertEquals(listOf("Daft Punk", "Moby"), ar.map { it.name })
        assertEquals("10 млн подписчиков", ar[0].subtitle)
    }

    @Test fun moods_and_genres_tiles() {
        val m = PageParsers.parseMoods(Fixtures.load("synthetic_moods.json"))
        assertEquals(3, m.size)
        assertEquals("Грусть", m[0].title)
        assertEquals("FEmusic_moods_and_genres_category", m[0].endpoint.browseId)
        assertEquals("ggMPOg1uX1ZSWWZWYm5uYjFo", m[0].endpoint.params)
        assertEquals("Настроения и моменты", m[0].group)
        assertEquals(4288585374L, m[0].color)
        assertEquals("Жанры", m[2].group)
    }

    @Test fun synced_lyrics_android_music_format() {
        val l = PageParsers.parseLyrics(Fixtures.load("synthetic_lyrics_synced.json"))!!
        assertEquals(2, l.synced!!.size)
        assertEquals(1200L, l.synced!![0].startMs)
        assertEquals("We're gonna celebrate", l.synced!![1].text)
        assertEquals("One more time\nWe're gonna celebrate", l.text)
    }

    @Test fun broken_items_do_not_break_the_page() {
        // Полка с мусорным элементом между двумя нормальными: нормальные должны разобраться.
        val json = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"contents":[{"musicShelfRenderer":{"title":{"runs":[{"text":"T"}]},"contents":[
              {"musicResponsiveListItemRenderer":{"flexColumns":"oops"}},
              {"musicResponsiveListItemRenderer":{"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Ok","navigationEndpoint":{"watchEndpoint":{"videoId":"abcdefghijk"}}}]}}}],"playlistItemData":{"videoId":"abcdefghijk"}}},
              {"unknownRenderer":{}}, 42, null]}}]}""",
        )
        val s = PageParsers.pageSections(json)
        assertEquals(1, s.size)
        assertEquals(1, s[0].items.size)
    }

    @Test fun garbage_input_gives_empty_results() {
        val empty = kotlinx.serialization.json.Json.parseToJsonElement("{}")
        assertTrue(PageParsers.parseSearch(empty).sections.isEmpty())
        assertTrue(PageParsers.parseQueue(empty).items.isEmpty())
        assertNull(PageParsers.parseLyrics(empty))
        assertEquals("", PageParsers.parseArtist("UCx", empty).name)
        assertTrue(PageParsers.parsePlaylist("PLx", empty).tracks.isEmpty())
        assertNotNull(PageParsers.parseAlbum("MPREb_x", empty))
    }
}
