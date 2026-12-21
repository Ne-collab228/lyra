package com.volna.music.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.volna.music.domain.*
import com.volna.music.domain.model.*
import com.volna.music.ui.components.CoverAccent
import com.volna.music.ui.components.LocalWaveFrozenTime
import com.volna.music.ui.components.LocalWaveRenderMode
import com.volna.music.ui.components.MotionSeen
import com.volna.music.ui.components.WaveRenderMode
import com.volna.music.ui.di.DemoData
import com.volna.music.ui.screens.home.WaveReaction
import com.volna.music.ui.screens.player.PlayerUi
import com.volna.music.ui.screens.wave.WaveCallbacks
import com.volna.music.ui.screens.wave.WaveScreenContent
import com.volna.music.ui.screens.wave.syntheticBands
import com.volna.music.ui.theme.LocalMotionEnabled
import com.volna.music.ui.theme.VolnaTheme
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Кадры экрана «Волна» (docs/screenshots/wave/) на тестовом сигнале. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xxhdpi")
class WaveScreenShotsTest {
    @get:Rule val rule = createComposeRule()
    private val dir = File(File(System.getProperty("roborazzi.output.dir") ?: "build/screenshots"), "wave")

    @Before fun reset() { MotionSeen.clear() }

    private val tracks = DemoData.tracks
    private val queue = listOf(tracks[8], tracks[15], tracks[19], tracks[10], tracks[5], tracks[22])
    private val playing = PlayerUi(
        track = tracks[19], isPlaying = true, queue = queue, currentIndex = 2,
        source = QueueSource.Wave(WaveSeed.MyWave), isWave = true,
    )
    private val warm = CoverAccent(Color(0xFFFF7A3D), Color(0xFFFFC045))
    private val cold = CoverAccent(Color(0xFF3D6BFF), Color(0xFFB04DFF))

    private fun frame(
        name: String, ui: PlayerUi, accent: CoverAccent, bandsAt: Float? = 0.02f, frozen: Float? = 1.8f, motion: Boolean = true,
        rx: Pair<WaveReaction, Float>? = null,
    ) {
        val bands = bandsAt?.let { syntheticBands(it) } ?: Bands.Silent
        rule.setContent {
            CompositionLocalProvider(
                LocalWaveRenderMode provides WaveRenderMode.Canvas, LocalWaveFrozenTime provides frozen,
            ) {
                VolnaTheme(ThemeMode.BLACK) {
                    // VolnaTheme сам задаёт LocalMotionEnabled по системной настройке — переопределяем внутри него
                    CompositionLocalProvider(LocalMotionEnabled provides motion) {
                        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                            WaveScreenContent(ui, accent, { bands }, WaveCallbacks(), style = "В дороге · Спокойное · Любимое", reactionFrame = rx)
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
        rule.onRoot().captureRoboImage(File(dir, "$name.png").path)
    }

    @Test fun playingWarm() = frame("wave_1_playing_warm", playing, warm)
    @Test fun playingCold() = frame("wave_2_playing_cold", playing.copy(track = tracks[3], currentIndex = 3, queue = queue.toMutableList().also { it[3] = tracks[3] }), cold)
    @Test fun paused() = frame("wave_3_paused", playing.copy(isPlaying = false), warm, bandsAt = null)
    @Test fun likeMorph() = frame("wave_4_like_morph", playing.copy(like = LikeStatus.LIKE), warm, rx = WaveReaction.Like to 0.75f)
    @Test fun dislike() = frame("wave_5_dislike", playing.copy(like = LikeStatus.DISLIKE), warm, rx = WaveReaction.Dislike to 0.8f)
    @Test fun reducedMotion() = frame("wave_6_reduced_motion", playing, warm, bandsAt = null, frozen = null, motion = false)

    @Test @Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
    fun smallPhone() = frame("wave_7_small_phone", playing.copy(like = LikeStatus.LIKE), warm)

    @Test @Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi")
    fun largePhone() = frame("wave_8_large_phone", playing, cold)

    @Test fun syntheticBeatIsPeriodicAndBounded() {
        val kickOn = syntheticBands(0.0f).bass
        val kickOff = syntheticBands(0.25f).bass
        assertTrue(kickOn > 0.9f && kickOff < 0.35f)
        assertTrue(syntheticBands(0.5f).bass > 0.9f) // 120 BPM: доля каждые 0.5 с
        for (i in 0..400) {
            val b = syntheticBands(i * 0.037f)
            assertTrue(b.bass in 0f..1f && b.mid in 0f..1f && b.treble in 0f..1f)
        }
    }
}
