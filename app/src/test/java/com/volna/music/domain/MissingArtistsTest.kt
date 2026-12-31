package com.volna.music.domain

import com.volna.music.domain.model.Album
import com.volna.music.domain.model.AlbumSummary
import com.volna.music.domain.model.Artist
import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.BrowseEndpoint
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.Page
import com.volna.music.domain.model.Playlist
import com.volna.music.domain.model.Section
import com.volna.music.domain.model.Track
import com.volna.music.ui.di.DemoMusicRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class MissingArtistsTest {
    private val artist = ArtistRef("UC1", "Артист")

    @Test fun asksOncePerTrackOnlyWhenArtistIsMissing() = runTest(UnconfinedTestDispatcher()) {
        val asked = ArrayList<String>()
        val found = ArrayList<Pair<String, List<ArtistRef>>>()
        var fail = true
        val missing = MissingArtists(this, { id ->
            asked += id
            if (id == "net" && fail) throw java.io.IOException("нет сети")
            Track(id, "t", if (id == "empty") emptyList() else listOf(artist))
        }) { id, artists -> found += id to artists }

        missing.check(Track("has", "t", listOf(artist)))
        missing.check(null)
        missing.check(Track("a", "t"))
        missing.check(Track("empty", "t"))
        missing.check(Track("empty", "t"))
        missing.check(Track("net", "t"))
        fail = false
        missing.check(Track("net", "t"))
        // тот же трек в новой очереди: ответ уже известен, второго запроса нет
        missing.check(Track("a", "t"))

        assertEquals(listOf("a", "empty", "net", "net"), asked)
        assertEquals(listOf("a", "net", "a"), found.map { it.first })
    }

    /** Список «Песни» артиста без колонки артиста (как у вошедшего): имя берётся со страницы. */
    @Test fun songsOfArtistGetHisName() = runTest {
        val music = object : MusicRepository by DemoMusicRepository() {
            override suspend fun artist(id: String) = Artist(
                id, "Артист",
                sections = listOf(Section("Песни", null, listOf(BrowseItem.TrackItem(Track("s0", "Хит"))), BrowseEndpoint("VLsongs"))),
            )
            override suspend fun playlist(id: String, continuation: String?) =
                Playlist(id, "Песни", tracks = listOf(Track("p1", "Без артиста"), Track("p2", "С гостем", listOf(ArtistRef(null, "Гость")))))
            override suspend fun artistReleases(artistId: String, continuation: String?) = Page(emptyList<AlbumSummary>())
            override suspend fun album(id: String) = Album(id, null, id, emptyList(), tracks = emptyList())
        }
        val state = MutableStateFlow(ArtistCatalog())
        ArtistCatalogLoader(music).load("UC1", state)
        val byId = state.value.songs!!.associateBy { it.videoId }
        assertEquals(listOf(artist), byId.getValue("p1").artists)
        assertEquals("Гость", byId.getValue("p2").artistsText)
    }
}
