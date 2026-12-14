package com.volna.music.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.volna.music.domain.*
import com.volna.music.domain.model.*
import com.volna.music.ui.components.AuraBackground
import com.volna.music.ui.components.BottomChromeScrim
import com.volna.music.ui.components.BrandAura
import com.volna.music.ui.components.CoverAccent
import com.volna.music.ui.components.ItemActions
import com.volna.music.ui.components.Load
import com.volna.music.ui.components.LocalChromeBottomPadding
import com.volna.music.ui.components.LocalCoverAccent
import com.volna.music.ui.components.LocalWaveFrozenTime
import com.volna.music.ui.components.LocalWaveRenderMode
import com.volna.music.ui.components.MotionSeen
import com.volna.music.ui.components.WaveRenderMode
import com.volna.music.ui.components.stageOf
import com.volna.music.ui.di.DemoData
import com.volna.music.ui.navigation.PlayerSheetLayer
import com.volna.music.ui.navigation.Tab
import com.volna.music.ui.navigation.VolnaNavigationBar
import com.volna.music.ui.screens.home.HomeContent
import com.volna.music.ui.screens.home.HomeUi
import com.volna.music.ui.screens.home.WaveHero
import com.volna.music.ui.screens.home.WaveUi
import com.volna.music.ui.screens.player.FullPlayerContent
import com.volna.music.ui.screens.player.MiniPlayer
import com.volna.music.ui.screens.player.PlayerCallbacks
import com.volna.music.ui.screens.player.PlayerUi
import com.volna.music.ui.theme.Dimens
import com.volna.music.ui.theme.Motion
import com.volna.music.ui.theme.VolnaTheme
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Кадры промежуточных состояний анимаций (docs/screenshots/motion/): блок «Моя волна», раскрытие плеера,
 * смена трека. Часы Compose остановлены и двигаются вручную (mainClock.advanceTimeBy).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xxhdpi")
class MotionShotsTest {
    @get:Rule val rule = createComposeRule()
    private val dir = File(File(System.getProperty("roborazzi.output.dir") ?: "build/screenshots"), "motion")

    @Before fun reset() { MotionSeen.clear() }

    private fun shot(name: String) = rule.onRoot().captureRoboImage(File(dir, "$name.png").path)

    private val tracks = DemoData.tracks
    private val queueTracks = listOf(tracks[8], tracks[15], tracks[19], tracks[10], tracks[5], tracks[22])
    private val playerUi = PlayerUi(
        track = tracks[19], isPlaying = true, positionMs = 83_000, bufferedMs = 140_000, durationMs = 225_000,
        queue = queueTracks, currentIndex = 2, source = QueueSource.Wave(WaveSeed.MyWave), like = LikeStatus.LIKE, isWave = true,
        streamTech = StreamTech("opus", 160, 48_000), audioOutput = AudioOutput("HOCO W35", AudioOutputKind.BLUETOOTH),
    )

    private fun setContent(frozen: Float? = 2.4f, content: @Composable () -> Unit) {
        rule.setContent {
            CompositionLocalProvider(LocalWaveRenderMode provides WaveRenderMode.Canvas, LocalWaveFrozenTime provides frozen) {
                VolnaTheme(ThemeMode.BLACK) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() } }
            }
        }
    }

    // ───────── «Моя волна»: фаза дыхания и подкраска цветом обложки ─────────

    @Composable
    private fun HeroFrame(ui: WaveUi, accent: CoverAccent?, rx: Pair<com.volna.music.ui.screens.home.WaveReaction, Float>? = null) {
        CompositionLocalProvider(LocalCoverAccent provides accent) {
            Box(Modifier.fillMaxSize()) {
                AuraBackground(BrandAura, Modifier.fillMaxSize())
                Column(Modifier.padding(top = 120.dp)) { WaveHero(ui, {}, {}, Modifier.padding(horizontal = 16.dp), reactionFrame = rx) }
            }
        }
    }

    private val idle = WaveUi(settings = WaveSettings(WaveActivity.ROAD, mood = WaveMood.CALM))
    private val playing = WaveUi(
        settings = WaveSettings(WaveActivity.WORK, WaveCharacter.DISCOVER), active = true, playing = true,
        trackTitle = "Midnight Current", trackArtist = "Lumen Drift",
    )

    private fun waveFrame(name: String, t: Float, ui: WaveUi, accent: CoverAccent? = null, rx: Pair<com.volna.music.ui.screens.home.WaveReaction, Float>? = null) {
        setContent(frozen = t) { HeroFrame(ui, accent, rx) }
        rule.waitForIdle()
        shot(name)
    }

    @Test fun waveIdle0() = waveFrame("wave_1_idle_t0", 0.2f, idle)
    @Test fun waveIdle1() = waveFrame("wave_2_idle_t1", 1.8f, idle)
    @Test fun wavePlayingBrand() = waveFrame("wave_3_playing_t0", 0.2f, playing)
    @Test fun wavePlayingBrand1() = waveFrame("wave_4_playing_t1", 1.8f, playing)
    @Test fun wavePlayingCoverWarm() =
        waveFrame("wave_5_playing_cover_warm", 1.8f, playing, CoverAccent(Color(0xFFFF7A3D), Color(0xFFFFC045)))
    @Test fun wavePlayingCoverCold() =
        waveFrame("wave_6_playing_cover_cold", 1.8f, playing, CoverAccent(Color(0xFF3D6BFF), Color(0xFFB04DFF)))

    private val warm = CoverAccent(Color(0xFFFF7A3D), Color(0xFFFFC045))
    private val paused = playing.copy(playing = false)
    private val liked = playing.copy(trackId = "x", like = LikeStatus.LIKE)
    private val disliked = playing.copy(trackId = "x", like = LikeStatus.DISLIKE)

    @Test fun wavePausedCoverTinted() = waveFrame("wave_7_paused_cover_tint", 1.8f, paused, warm)
    @Test fun waveLikePop() = waveFrame("wave_8_like_pop", 1.8f, liked, warm, com.volna.music.ui.screens.home.WaveReaction.Like to 0.75f)
    @Test fun waveLikeFade() = waveFrame("wave_9_like_fade", 1.8f, liked, warm, com.volna.music.ui.screens.home.WaveReaction.Like to 0.3f)
    @Test fun waveDislike() = waveFrame("wave_10_dislike", 1.8f, disliked, warm, com.volna.music.ui.screens.home.WaveReaction.Dislike to 0.8f)

    // ───────── раскрытие плеера ─────────

    @Test fun playerExpand() {
        val expansion = Animatable(0f)
        rule.mainClock.autoAdvance = false
        setContent {
            Box(Modifier.fillMaxSize()) {
                AuraBackground(BrandAura, Modifier.fillMaxSize())
                CompositionLocalProvider(LocalChromeBottomPadding provides Dimens.NavBarHeight + Dimens.MiniPlayerHeight + Dimens.MiniPlayerGap) {
                    HomeContent(
                        ui = HomeUi(forYou = Load.Ready(emptyList()), userName = "Алексей", isGuest = false), wave = playing,
                        actions = ItemActions.None, onTab = {}, onRefresh = {}, onRetry = {}, onWavePlay = {}, onWaveSettings = {},
                        onQuick = {}, onProfile = {}, onMood = {}, hour = 19,
                    )
                    BottomChromeScrim(Dimens.NavBarHeight + Dimens.MiniPlayerHeight + Dimens.MiniPlayerGap)
                }
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    Column(Modifier.align(Alignment.BottomCenter)) {
                        MiniPlayer(
                            playerUi, {}, {}, {}, {}, {},
                            Modifier.padding(bottom = Dimens.MiniPlayerGap).graphicsLayer { alpha = 1f - stageOf(expansion.value, 0f, 0.3f) },
                        )
                        VolnaNavigationBar(Tab.Home, {}, waveActive = true)
                    }
                    LaunchedEffect(Unit) { expansion.animateTo(1f, Motion.playerOpen()) }
                    PlayerSheetLayer(expansion, 0.dp, playerUi.track, true, {}, {}) { exp, coverAlpha ->
                        FullPlayerContent(playerUi, PlayerCallbacks(), expansion = exp, coverAlpha = coverAlpha)
                    }
                }
            }
        }
        rule.mainClock.advanceTimeByFrame()
        val steps = listOf(48L, 64L, 80L, 112L, 400L)
        steps.forEachIndexed { i, ms ->
            rule.mainClock.advanceTimeBy(ms)
            shot("player_expand_${i + 1}")
        }
    }

    // ───────── смена трека в плеере (вперёд) ─────────

    @Test fun trackChange() {
        val ui = mutableStateOf(playerUi)
        setContent { FullPlayerContent(ui.value, PlayerCallbacks()) }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        shot("track_change_0")
        rule.runOnIdle { ui.value = playerUi.copy(currentIndex = 3, track = queueTracks[3], like = LikeStatus.NONE) }
        rule.mainClock.advanceTimeByFrame()
        listOf(80L, 80L, 120L, 600L).forEachIndexed { i, ms ->
            rule.mainClock.advanceTimeBy(ms)
            shot("track_change_${i + 1}")
        }
    }
}
