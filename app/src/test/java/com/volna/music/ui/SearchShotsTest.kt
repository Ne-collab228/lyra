package com.volna.music.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.volna.music.data.innertube.Fixtures
import com.volna.music.data.innertube.InnertubeLog
import com.volna.music.data.innertube.parse.PageParsers
import com.volna.music.domain.model.BrowseItem
import com.volna.music.ui.components.ItemActions
import com.volna.music.ui.components.Load
import com.volna.music.ui.screens.search.SearchContent
import com.volna.music.ui.screens.search.SearchUi
import com.volna.music.ui.theme.VolnaTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Выдача «Всё» на телефоне по сохранённому ответу: лучший результат и сразу артист. Кадр — в build/frames. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-xxhdpi")
class SearchShotsTest {
    @get:Rule val rule = createComposeRule()

    @Test fun rankedResultsOnPhone() {
        InnertubeLog.sink = { _, _, _ -> }
        val sections = PageParsers.parseSearchAll("дуло", Fixtures.load("search_dulo.json")).sections.map { s ->
            // обложки не грузим: тесту не нужна сеть
            s.copy(items = s.items.map { i ->
                when (i) {
                    is BrowseItem.TrackItem -> BrowseItem.TrackItem(i.track.copy(thumbnailUrl = null))
                    is BrowseItem.AlbumItem -> BrowseItem.AlbumItem(i.album.copy(thumbnailUrl = null))
                    is BrowseItem.ArtistItem -> BrowseItem.ArtistItem(i.artist.copy(thumbnailUrl = null))
                    is BrowseItem.PlaylistItem -> BrowseItem.PlaylistItem(i.playlist.copy(thumbnailUrl = null))
                }
            })
        }
        rule.setContent {
            VolnaTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    SearchContent(
                        ui = SearchUi(query = "дуло", submitted = "дуло", results = Load.Ready(sections)),
                        actions = ItemActions.None, onQuery = {}, onSubmit = {}, onFilter = {}, onClear = {}, onRetry = {},
                        onRemoveHistory = {}, onClearHistory = {}, onMood = {}, onPlayLinked = {}, onOpenLink = {},
                    )
                }
            }
        }
        rule.waitForIdle()
        rule.onAllNodesWithText("MORGENSHTERN", substring = true).onFirst().assertIsDisplayed()
        rule.onRoot().captureRoboImage(File("build/frames").apply { mkdirs() }.resolve("search-phone.png").path)
    }
}
