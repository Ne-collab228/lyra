package com.volna.music.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.volna.music.domain.Bands
import com.volna.music.domain.ThemeMode
import com.volna.music.domain.model.ArtistRef
import com.volna.music.ui.components.CoverAccent
import com.volna.music.ui.components.LocalWaveFrozenTime
import com.volna.music.ui.components.LocalWaveRenderMode
import com.volna.music.ui.components.WaveRenderMode
import com.volna.music.ui.di.DemoData
import com.volna.music.ui.screens.player.PlayerUi
import com.volna.music.ui.screens.wave.WaveCallbacks
import com.volna.music.ui.screens.wave.WaveScreenContent
import com.volna.music.ui.theme.LocalMotionEnabled
import com.volna.music.ui.theme.VolnaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Экран «Волна»: артист ведёт на страницу артиста, название — в плеер. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xxhdpi")
class WaveArtistTapTest {
    @get:Rule val rule = createComposeRule()

    private var player = 0
    private var artists = 0

    private fun show(refs: List<ArtistRef>) = rule.setContent {
        CompositionLocalProvider(LocalWaveRenderMode provides WaveRenderMode.Canvas, LocalWaveFrozenTime provides 1.8f) {
            VolnaTheme(ThemeMode.BLACK) {
                CompositionLocalProvider(LocalMotionEnabled provides false) {
                    Surface(Modifier.fillMaxSize()) {
                        WaveScreenContent(
                            PlayerUi(track = DemoData.tracks[0].copy(artists = refs), isPlaying = true, isWave = true),
                            CoverAccent(androidx.compose.ui.graphics.Color.Red, androidx.compose.ui.graphics.Color.Blue),
                            { Bands.Silent },
                            WaveCallbacks(openPlayer = { player++ }, openArtists = { artists++ }),
                        )
                    }
                }
            }
        }
    }

    @Test fun artistTapOpensArtistsNotPlayer() {
        show(listOf(ArtistRef("UC1", "Артист")))
        rule.onNodeWithTag("waveArtist").performClick()
        assertEquals(1, artists)
        assertEquals(0, player)
    }

    @Test fun titleTapOpensPlayer() {
        show(listOf(ArtistRef("UC1", "Артист")))
        rule.onNodeWithTag("waveTitle").performClick()
        assertEquals(1, player)
        assertEquals(0, artists)
    }

    @Test fun artistAreaIsTallEnoughAndBelowTitle() {
        show(listOf(ArtistRef("UC1", "Артист")))
        val artist = rule.onNodeWithTag("waveArtist")
        artist.assertHeightIsAtLeast(48.dp)
        assertTrue(artist.getBoundsInRoot().top >= rule.onNodeWithTag("waveTitle").getBoundsInRoot().bottom)
    }

    @Test fun artistWithoutPageIsDisabledAndDoesNotOpenPlayer() {
        show(listOf(ArtistRef(null, "Без ссылки")))
        rule.onNodeWithTag("waveArtist").assertIsNotEnabled().performClick()
        assertEquals(0, artists)
        assertEquals(0, player)
    }
}
