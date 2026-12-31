package com.volna.music.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.volna.music.domain.*
import com.volna.music.domain.model.*
import androidx.compose.ui.graphics.Color
import com.volna.music.ui.components.AuraBackground
import com.volna.music.ui.components.BottomChromeScrim
import com.volna.music.ui.components.BrandAura
import com.volna.music.ui.components.ItemActions
import com.volna.music.ui.theme.Dimens
import com.volna.music.ui.components.Load
import com.volna.music.ui.components.LocalChromeBottomPadding
import com.volna.music.ui.components.LocalWaveFrozenTime
import com.volna.music.ui.components.LocalWaveRenderMode
import com.volna.music.ui.components.OverflowAction
import com.volna.music.ui.components.TracksDetailScreen
import com.volna.music.ui.components.WaveRenderMode
import com.volna.music.ui.di.DemoData
import com.volna.music.ui.navigation.CollectionTab
import com.volna.music.ui.navigation.Tab
import com.volna.music.ui.navigation.VolnaNavigationBar
import com.volna.music.ui.screens.artist.ArtistContent
import com.volna.music.ui.screens.collection.CollectionContent
import com.volna.music.ui.screens.collection.CollectionUi
import com.volna.music.ui.screens.home.HomeContent
import com.volna.music.ui.screens.home.HomeTab
import com.volna.music.ui.screens.home.HomeUi
import com.volna.music.ui.screens.home.WaveSettingsContent
import com.volna.music.ui.screens.home.WaveUi
import com.volna.music.ui.screens.onboarding.OnboardingContent
import com.volna.music.ui.screens.onboarding.OnboardingUi
import com.volna.music.ui.screens.player.FullPlayerContent
import com.volna.music.ui.screens.player.MiniPlayer
import com.volna.music.ui.screens.player.PlayerCallbacks
import com.volna.music.ui.screens.player.PlayerUi
import com.volna.music.ui.screens.player.LyricsSheetContent
import com.volna.music.ui.screens.player.LyricsUi
import com.volna.music.ui.screens.player.QueueSheetContent
import com.volna.music.ui.theme.SheetShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import com.volna.music.ui.screens.search.SearchContent
import com.volna.music.ui.screens.search.SearchUi
import com.volna.music.ui.screens.settings.SettingsContent
import com.volna.music.ui.screens.settings.SettingsUi
import com.volna.music.ui.theme.VolnaTheme
import com.volna.music.ui.theme.volna
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

import com.volna.music.ui.season.NewYearPrompt
import com.volna.music.ui.season.SeasonSnow
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals

/** Кадры новогоднего оформления на телефоне; ложатся в build/frames/new-year. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xxhdpi")
class NewYearShotsTest {
    @get:Rule val rule = createComposeRule()

    private fun shot(name: String, theme: ThemeMode, scrollTo: String? = null, content: @Composable () -> Unit) {
        rule.setContent {
            CompositionLocalProvider(LocalWaveRenderMode provides WaveRenderMode.Canvas, LocalWaveFrozenTime provides 2.4f) {
                VolnaTheme(theme, festive = true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() }
                }
            }
        }
        rule.waitForIdle()
        if (scrollTo != null) {
            rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(scrollTo))
            rule.waitForIdle()
        }
        rule.onRoot().captureRoboImage(File("build/frames/new-year").apply { mkdirs() }.resolve("$name.png").path)
    }

    private val tracks = DemoData.tracks
    private val sections = listOf(
        Section("Слушать снова", null, DemoData.trackItems(0, 8), BrowseEndpoint("x")),
        Section("Подборки для вас", "Собрали по вашему вкусу", DemoData.playlists.map { BrowseItem.PlaylistItem(it) }, BrowseEndpoint("x")),
        Section("Новые релизы", null, DemoData.albums.map { BrowseItem.AlbumItem(it) }, BrowseEndpoint("x")),
        Section("Похожие исполнители", null, DemoData.artists.take(8).map { BrowseItem.ArtistItem(it) }),
    )

    private val queueTracks = listOf(tracks[8], tracks[15], tracks[19], tracks[10], tracks[5], tracks[22])

    private val playerUi = PlayerUi(
        track = tracks[19], isPlaying = true, positionMs = 83_000, bufferedMs = 140_000, durationMs = 225_000,
        queue = queueTracks, currentIndex = 2, source = QueueSource.Wave(WaveSeed.MyWave), like = LikeStatus.LIKE, isWave = true,
        waveUpcoming = listOf(tracks[10], tracks[5], tracks[22], tracks[1]), wavePlayed = listOf(tracks[8], tracks[15]),
        streamTech = StreamTech("opus", 160, 48_000), audioOutput = AudioOutput("HOCO W35", AudioOutputKind.BLUETOOTH),
    )

    /** Экран + мини-плеер + нижняя навигация, как в приложении (фон «Ауры» и стекло с blur). */
    @Composable
    private fun Frame(tab: Tab, mini: Boolean, glow: List<Color> = BrandAura, content: @Composable () -> Unit) {
        val bottom = Dimens.NavBarHeight + if (mini) Dimens.MiniPlayerHeight + Dimens.MiniPlayerGap else 0.dp
        // Robolectric (native graphics) не умеет RenderEffect-размытие: стекло рисуется запасной заливкой.
        Box(Modifier.fillMaxSize()) {
            CompositionLocalProvider(LocalChromeBottomPadding provides bottom) {
                if (MaterialTheme.volna.isDark) AuraBackground(glow, Modifier.fillMaxSize()) else SeasonSnow()
                content()
                BottomChromeScrim(bottom)
                Column(Modifier.align(Alignment.BottomCenter)) {
                    if (mini) MiniPlayer(playerUi, {}, {}, {}, {}, {}, Modifier.padding(bottom = Dimens.MiniPlayerGap))
                    VolnaNavigationBar(tab, {}, waveActive = mini)
                }
            }
        }
    }

    @Composable
    private fun Home() = Frame(Tab.Home, mini = true) {
        HomeContent(
            ui = HomeUi(forYou = Load.Ready(sections), userName = "Алексей", isGuest = false),
            wave = WaveUi(settings = WaveSettings(WaveActivity.ROAD, mood = WaveMood.CALM)), actions = ItemActions.None,
            onTab = {}, onRefresh = {}, onRetry = {}, onWavePlay = {}, onWaveSettings = {}, onQuick = {}, onProfile = {}, onMood = {},
        )
    }

    @Composable
    private fun Settings() = Frame(Tab.Profile, mini = false) {
        SettingsContent(SettingsUi(AppSettings(newYear = true)), {}, {}, {}, {}, {}, {}, {}, {}, {})
    }

    @Test fun homeDark() = shot("phone-home-dark", ThemeMode.BLACK) { Home() }
    @Test fun homeAura() = shot("phone-home-aura", ThemeMode.AURA) { Home() }
    @Test fun homeLight() = shot("phone-home-light", ThemeMode.LIGHT) { Home() }
    @Test fun playerDark() = shot("phone-player-dark", ThemeMode.BLACK) { FullPlayerContent(playerUi, PlayerCallbacks()) }
    @Test fun playerLight() = shot("phone-player-light", ThemeMode.LIGHT) { FullPlayerContent(playerUi, PlayerCallbacks()) }
    @Test fun settingsDark() = shot("phone-settings-dark", ThemeMode.BLACK, "Сбросить статистику волны") { Settings() }
    @Test fun settingsLight() = shot("phone-settings-light", ThemeMode.LIGHT, "Сбросить статистику волны") { Settings() }
    @Test fun promptDark() = shot("phone-prompt-dark", ThemeMode.BLACK) { NewYearPrompt(ThemeMode.BLACK, {}) }
    @Test fun promptLight() = shot("phone-prompt-light", ThemeMode.LIGHT) { NewYearPrompt(ThemeMode.LIGHT, {}) }

    @Test @Config(qualifiers = "w360dp-h640dp-xhdpi") fun promptButtonsStayOnSmallScreen() {
        val answers = mutableListOf<Boolean>()
        rule.setContent {
            CompositionLocalProvider(LocalWaveFrozenTime provides 2.4f) {
                VolnaTheme(ThemeMode.BLACK) { NewYearPrompt(ThemeMode.BLACK, { answers += it }) }
            }
        }
        rule.onNodeWithText("Не сейчас").performClick()
        rule.onNodeWithText("Включить").performClick()
        assertEquals(listOf(false, true), answers)
        rule.onRoot().captureRoboImage(File("build/frames/new-year").apply { mkdirs() }.resolve("phone-prompt-small.png").path)
    }
}
