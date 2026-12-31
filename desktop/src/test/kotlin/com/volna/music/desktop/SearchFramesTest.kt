@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.volna.music.desktop

import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Density
import com.volna.music.data.innertube.parse.PageParsers
import com.volna.music.desktop.debug.DemoMusic
import com.volna.music.desktop.ui.BackDispatcher
import com.volna.music.desktop.ui.LocalBackDispatcher
import com.volna.music.domain.ThemeMode
import com.volna.music.domain.model.BrowseItem
import com.volna.music.ui.LocalWideRows
import com.volna.music.ui.components.ItemActions
import com.volna.music.ui.components.Load
import com.volna.music.ui.screens.artist.ArtistTracksContent
import com.volna.music.ui.screens.artist.ArtistTracksUi
import com.volna.music.ui.screens.search.SearchContent
import com.volna.music.ui.screens.search.SearchUi
import com.volna.music.ui.theme.VolnaTheme
import kotlinx.serialization.json.Json
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.swing.SwingUtilities

/** Поиск и «Все треки» с поиском на ширине ПК; Esc сначала очищает поле. Кадры — в build/frames. */
class SearchFramesTest {
    private fun ui(block: () -> Unit) = SwingUtilities.invokeAndWait(block)

    private fun render(back: BackDispatcher, content: @Composable () -> Unit): ImageComposeScene {
        var scene: ImageComposeScene? = null
        val context = Context(AppPaths.filesDir)
        ui {
            scene = ImageComposeScene(1400, 900, Density(1.25f)) {
                CompositionLocalProvider(LocalContext provides context, LocalWideRows provides true, LocalBackDispatcher provides back) {
                    VolnaTheme(ThemeMode.BLACK) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() } }
                }
            }
        }
        return scene!!
    }

    private var frame = 0L
    private fun frames(scene: ImageComposeScene, n: Int = 30) = repeat(n) {
        ui { frame += 50_000_000L; scene.render(frame) }
        Thread.sleep(10)
    }

    private fun shot(scene: ImageComposeScene, name: String) = ui {
        frame += 50_000_000L
        val png = scene.render(frame).encodeToData(EncodedImageFormat.PNG)!!.bytes
        File("build/frames").apply { mkdirs() }.resolve("$name.png").writeBytes(png)
    }

    @Test(timeout = 120_000) fun searchResultsOnDesktop() {
        val json = Json.parseToJsonElement(File("../app/src/test/resources/innertube/search_dulo.json").readText())
        val sections = PageParsers.parseSearchAll("дуло", json).sections.map { s ->
            s.copy(items = s.items.map { i ->
                when (i) {
                    is BrowseItem.TrackItem -> BrowseItem.TrackItem(i.track.copy(thumbnailUrl = null))
                    is BrowseItem.AlbumItem -> BrowseItem.AlbumItem(i.album.copy(thumbnailUrl = null))
                    is BrowseItem.ArtistItem -> BrowseItem.ArtistItem(i.artist.copy(thumbnailUrl = null))
                    is BrowseItem.PlaylistItem -> BrowseItem.PlaylistItem(i.playlist.copy(thumbnailUrl = null))
                }
            })
        }
        val scene = render(BackDispatcher()) {
            SearchContent(
                ui = SearchUi(query = "дуло", submitted = "дуло", results = Load.Ready(sections)),
                actions = ItemActions.None, onQuery = {}, onSubmit = {}, onFilter = {}, onClear = {}, onRetry = {},
                onRemoveHistory = {}, onClearHistory = {}, onMood = {}, onPlayLinked = {}, onOpenLink = {},
            )
        }
        try {
            frames(scene)
            shot(scene, "search-pc")
            assertTrue(sections.size > 2)
        } finally {
            ui { scene.close() }
        }
    }

    @Test(timeout = 120_000) fun allTracksSearchOnDesktop() {
        val demo = DemoMusic()
        val tracks = demo.allTracks.map { it.copy(thumbnailUrl = null) }
        var query by mutableStateOf("")
        val back = BackDispatcher()
        val scene = render(back) {
            ArtistTracksContent(
                ui = ArtistTracksUi(tracks.first().artists.first().name, tracks, loadedReleases = 14, totalReleases = 60, listing = false),
                currentVideoId = null, isPlaying = false, downloads = emptyMap(),
                onBack = {}, onSort = {}, onRetry = {}, onTrack = {}, onPlayAll = {}, onShuffle = {}, onTrackMenu = {},
                query = query, onQuery = { query = it },
            )
        }
        try {
            frames(scene)
            query = tracks[2].title
            frames(scene)
            shot(scene, "artist-search-found-pc")
            query = "такого трека нет"
            frames(scene)
            shot(scene, "artist-search-empty-pc")
            ui { assertTrue("Esc очищает поиск", back.dispatch()) }
            frames(scene)
            assertEquals("", query)
            ui { assertTrue("поиск пуст: Esc уходит дальше, навигации", !back.dispatch()) }
        } finally {
            ui { scene.close() }
        }
    }
}
