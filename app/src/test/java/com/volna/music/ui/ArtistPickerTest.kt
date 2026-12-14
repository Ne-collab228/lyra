package com.volna.music.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.captureRoboImage
import com.volna.music.domain.model.ArtistRef
import com.volna.music.ui.components.ArtistPickerContent
import com.volna.music.ui.components.ArtistPickerHost
import com.volna.music.ui.di.DemoMusicRepository
import com.volna.music.ui.navigation.Route
import com.volna.music.ui.navigation.UiCoordinator
import com.volna.music.ui.theme.SheetShape
import com.volna.music.domain.ThemeMode
import com.volna.music.ui.theme.VolnaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Выбор исполнителя: один артист — сразу переход, несколько — шторка со списком. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xxhdpi")
class ArtistPickerTest {
    @get:Rule val rule = createComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val coordinator = UiCoordinator(
        DemoMusicRepository(), FakeDownloads(), FakeSettings(), FakePlayer(), RecordingBus(), scope,
    )
    private val nav = Channel<Route>(Channel.UNLIMITED).also { ch -> scope.launch { coordinator.navCommands.collect { ch.send(it) } } }

    private val three = listOf(ArtistRef("UC1", "Артист Один"), ArtistRef("UC2", "Артист Два"), ArtistRef("UC3", "Артист Три"))

    private fun host() = rule.setContent {
        VolnaTheme(ThemeMode.BLACK) { Surface(Modifier.fillMaxSize()) { ArtistPickerHost(coordinator) } }
    }

    @Test fun singleArtistNavigatesImmediately() {
        host()
        coordinator.openArtists(listOf(ArtistRef("UC1", "Solo")))
        rule.waitForIdle()
        assertEquals(Route.Artist("UC1"), nav.tryReceive().getOrNull())
        assertNull(coordinator.artistPicker.value)
    }

    @Test fun artistWithoutIdDoesNothing() {
        host()
        coordinator.openArtists(listOf(ArtistRef(null, "Без ссылки")))
        rule.waitForIdle()
        assertNull(nav.tryReceive().getOrNull())
        assertNull(coordinator.artistPicker.value)
    }

    @Test fun threeArtistsShowListAndTapNavigates() {
        host()
        coordinator.openArtists(three)
        rule.waitForIdle()
        assertNull("до выбора навигации нет", nav.tryReceive().getOrNull())
        three.forEach { rule.onNodeWithTag("artist:${it.id}").assertExists() }
        rule.onNodeWithTag("artist:UC2").performClick()
        rule.waitForIdle()
        assertEquals(Route.Artist("UC2"), nav.tryReceive().getOrNull())
        assertNull(coordinator.artistPicker.value)
    }

    @Test fun artistWithoutIdIsDisabledInList() {
        host()
        coordinator.openArtists(listOf(ArtistRef("UC1", "Со ссылкой"), ArtistRef(null, "Без ссылки")))
        rule.waitForIdle()
        rule.onNodeWithTag("artist:Без ссылки").assertIsNotEnabled()
    }

    @Test fun pickerSheetShot() {
        val dir = File(System.getProperty("roborazzi.output.dir") ?: "build/screenshots")
        rule.setContent {
            VolnaTheme(ThemeMode.BLACK) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.BottomCenter) {
                        Surface(color = com.volna.music.ui.theme.sheetContainerColor, shape = SheetShape) {
                            ArtistPickerContent(three + ArtistRef(null, "Гость без ссылки")) {}
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
        rule.onRoot().captureRoboImage(File(dir, "artist_picker.png").path)
    }
}
