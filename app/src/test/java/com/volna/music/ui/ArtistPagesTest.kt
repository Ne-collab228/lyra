package com.volna.music.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.github.takahirom.roborazzi.captureRoboImage
import com.volna.music.domain.TrackSort
import com.volna.music.domain.model.AlbumSummary
import com.volna.music.domain.model.Artist
import com.volna.music.domain.model.BrowseEndpoint
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.Page
import com.volna.music.domain.model.Section
import com.volna.music.domain.MusicRepository
import com.volna.music.ui.components.ItemActions
import com.volna.music.ui.components.Load
import com.volna.music.ui.di.DemoData
import com.volna.music.ui.di.DemoMusicRepository
import com.volna.music.ui.screens.artist.ArtistContent
import com.volna.music.ui.screens.artist.ArtistTracksContent
import com.volna.music.ui.screens.artist.ArtistTracksUi
import com.volna.music.ui.screens.browse.BrowseGrid
import com.volna.music.ui.screens.browse.BrowseViewModel
import com.volna.music.ui.theme.VolnaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Страница «Синглы и выпуски», «Все треки» и кнопки артиста на узком телефоне (360 dp). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-xxhdpi")
class ArtistPagesTest {
    @get:Rule val rule = createComposeRule()

    private fun show(content: @Composable () -> Unit) = rule.setContent {
        VolnaTheme { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() } }
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        val dir = File(System.getProperty("roborazzi.output.dir") ?: "build/screenshots")
        rule.onRoot().captureRoboImage(File(dir, "$name.png").path)
    }

    private fun bounds(text: String): Rect = rule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private val singles = (0 until 9).map { AlbumSummary("al$it", "Выпуск $it", year = "2025", type = "Сингл") }

    @Test fun releasesPageIsTwoColumnGrid() {
        var opened: String? = null
        show {
            BrowseGrid(
                Section("Синглы и выпуски", null, singles.map { BrowseItem.AlbumItem(it) }),
                pageTitle = "Синглы и выпуски", actions = ItemActions(openAlbum = { opened = it }), bottom = androidx.compose.ui.unit.Dp(0f),
            )
        }
        rule.waitForIdle()
        assertEquals("две карточки в ряду", bounds("Выпуск 0").top, bounds("Выпуск 1").top, 1f)
        assertTrue("третья ниже", bounds("Выпуск 2").top > bounds("Выпуск 0").bottom)
        rule.onNodeWithText("Синглы и выпуски").assertDoesNotExist()
        rule.onNodeWithText("Выпуск 1").performClick()
        assertEquals("al1", opened)
        shot("artist-releases-grid")
    }

    @Test fun allTracksScreen() {
        var sort: TrackSort? = null
        show {
            ArtistTracksContent(
                ui = ArtistTracksUi("Северный Берег", DemoData.tracks, loadedReleases = 14, totalReleases = 60, listing = false),
                currentVideoId = "vid1", isPlaying = true, downloads = emptyMap(),
                onBack = {}, onSort = { sort = it }, onRetry = {}, onTrack = {}, onPlayAll = {}, onShuffle = {}, onTrackMenu = {},
            )
        }
        for (label in listOf("Слушать", "Перемешать", "Сначала новые", "Сначала старые", "По алфавиту")) {
            rule.onNodeWithText(label).assertIsDisplayed()
        }
        rule.onNodeWithText("Загружено 24 трека, выпусков 14 из 60").assertIsDisplayed()
        assertEquals("кнопки сортировки в один ряд", bounds("Сначала новые").top, bounds("По алфавиту").top, 1f)
        rule.onNodeWithText("Список неполный", substring = true).assertDoesNotExist()
        shot("artist-all-tracks")
        rule.onNodeWithText("По алфавиту").performScrollTo().performClick()
        assertEquals(TrackSort.ALPHABET, sort)
    }

    @Test fun failedReleasesCanBeRetried() {
        var retried = false
        show {
            ArtistTracksContent(
                ui = ArtistTracksUi("Артист", DemoData.tracks.take(2), listing = false, finished = true, failedReleases = 3),
                currentVideoId = null, isPlaying = false, downloads = emptyMap(),
                onBack = {}, onSort = {}, onRetry = { retried = true }, onTrack = {}, onPlayAll = {}, onShuffle = {}, onTrackMenu = {},
            )
        }
        rule.onNodeWithText("Не удалось загрузить 3 выпуска").assertIsDisplayed()
        rule.onNodeWithText("Повторить").performClick()
        assertTrue(retried)
    }

    @Test fun partialListIsMarkedAndCanBeExtended() {
        var more = false
        show {
            ArtistTracksContent(
                ui = ArtistTracksUi(
                    "Артист", DemoData.tracks.take(3), TrackSort.OLDEST,
                    loadedReleases = 200, totalReleases = 1270, listing = false, finished = true,
                ),
                currentVideoId = null, isPlaying = false, downloads = emptyMap(),
                onBack = {}, onSort = {}, onRetry = {}, onTrack = {}, onPlayAll = {}, onShuffle = {}, onTrackMenu = {},
                onLoadMore = { more = true },
            )
        }
        rule.onNodeWithText("3 трека. Загружено 200 выпусков из 1270").assertIsDisplayed()
        rule.onNodeWithText("Список неполный", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Загрузить ещё").performClick()
        assertTrue(more)
    }

    @Test fun searchShowsOnlyMatchesAndSaysThatTheListIsPartial() {
        var played: String? = null
        var query by mutableStateOf("")
        val target = DemoData.tracks[3]
        show {
            ArtistTracksContent(
                ui = ArtistTracksUi("Артист", DemoData.tracks, loadedReleases = 14, totalReleases = 60, listing = false),
                currentVideoId = null, isPlaying = false, downloads = emptyMap(),
                onBack = {}, onSort = {}, onRetry = {}, onTrack = { played = it.videoId }, onPlayAll = {}, onShuffle = {}, onTrackMenu = {},
                query = query, onQuery = { query = it },
            )
        }
        rule.onNodeWithText("Название, альбом, гость").assertIsDisplayed()
        query = "  ${target.title.uppercase()} "
        rule.waitForIdle()
        rule.onNodeWithText("Найдено:", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Список ещё неполный: загружено выпусков 14 из 60").assertIsDisplayed()
        shot("artist-search-found")
        rule.onAllNodesWithText(target.title, useUnmergedTree = true).onLast().performClick()
        assertEquals(target.videoId, played)
        rule.onNodeWithContentDescription("Очистить").performClick()
        assertEquals("", query)
    }

    @Test fun nothingFoundOffersToLoadTheRest() {
        var more = false
        show {
            ArtistTracksContent(
                ui = ArtistTracksUi("Артист", DemoData.tracks.take(5), loadedReleases = 200, totalReleases = 1270, listing = false, finished = true),
                currentVideoId = null, isPlaying = false, downloads = emptyMap(),
                onBack = {}, onSort = {}, onRetry = {}, onTrack = {}, onPlayAll = {}, onShuffle = {}, onTrackMenu = {},
                onLoadMore = { more = true }, query = "такого трека нет",
            )
        }
        rule.onNodeWithText("Ничего не найдено").assertIsDisplayed()
        rule.onNodeWithText("Список неполный: искали в 200 выпусках из 1270").assertIsDisplayed()
        shot("artist-search-empty")
        rule.onNodeWithText("Загрузить ещё").performClick()
        assertTrue(more)
    }

    @Test fun artistButtonsFitNarrowPhone() {
        var all = false
        show {
            ArtistContent(
                state = Load.Ready(
                    Artist("a1", "Северный Берег", sections = listOf(Section("Популярное", null, DemoData.trackItems(0, 5)))),
                ),
                currentVideoId = null, isPlaying = false, onBack = {}, onRetry = {}, onPlay = {}, onWave = {},
                onAllTracks = { all = true }, onTrack = { _, _ -> }, onTrackMenu = {}, itemActions = ItemActions.None,
            )
        }
        rule.waitForIdle()
        val width = rule.onRoot().fetchSemanticsNode().boundsInRoot.width
        for (label in listOf("Слушать", "Все треки", "Волна артиста", "Подписаться")) {
            rule.onNodeWithText(label).assertIsDisplayed()
            val b = bounds(label)
            assertTrue("$label обрезана: $b", b.left >= 0f && b.right <= width && b.width > 0f)
            // подпись в одну строку: не выше 30 dp
            assertTrue("$label перенесена: $b", b.height <= 30 * 3)
        }
        shot("artist-buttons-360")
        rule.onNodeWithText("Все треки").performClick()
        assertTrue(all)
    }

    @get:Rule val main = MainDispatcherRule()

    @Test fun releasesPageLoadsContinuation() {
        val music = object : MusicRepository by DemoMusicRepository() {
            fun page(from: Int, next: String?) =
                Page(listOf(Section("", null, (from until from + 3).map { BrowseItem.AlbumItem(AlbumSummary("al$it", "$it")) })), next)
            override suspend fun browsePage(endpoint: BrowseEndpoint, continuation: String?) =
                if (continuation == null) page(0, "2") else page(3, null)
        }
        val vm = BrowseViewModel(music)
        vm.load(BrowseEndpoint("MPADx"))
        vm.loadMore()
        vm.loadMore()
        assertEquals(6, (vm.state.value as Load.Ready).data.single().items.size)
    }
}
