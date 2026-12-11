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

/** Скриншоты основных экранов в docs/screenshots/. Запуск: ./gradlew testDebugUnitTest --tests '*ScreenshotsTest*'. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xxhdpi")
class ScreenshotsTest {
    @get:Rule val rule = createComposeRule()

    private val dir = File(System.getProperty("roborazzi.output.dir") ?: "build/screenshots")

    private fun shot(name: String, theme: ThemeMode = ThemeMode.BLACK, content: @Composable () -> Unit) {
        rule.setContent {
            CompositionLocalProvider(
                LocalWaveRenderMode provides WaveRenderMode.Canvas,
                LocalWaveFrozenTime provides 2.4f,
            ) {
                VolnaTheme(theme) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() }
                }
            }
        }
        rule.waitForIdle()
        rule.onRoot().captureRoboImage(File(dir, "$name.png").path)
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
                if (MaterialTheme.volna.isDark) AuraBackground(glow, Modifier.fillMaxSize())
                content()
                BottomChromeScrim(bottom)
                Column(Modifier.align(Alignment.BottomCenter)) {
                    if (mini) MiniPlayer(playerUi, {}, {}, {}, {}, {}, Modifier.padding(bottom = Dimens.MiniPlayerGap))
                    VolnaNavigationBar(tab, {}, waveActive = mini)
                }
            }
        }
    }

    /** Фон «Ауры» для экранов без нижней навигации (детали, онбординг). */
    @Composable
    private fun AuraScreen(content: @Composable () -> Unit) {
        Box(Modifier.fillMaxSize()) {
            if (MaterialTheme.volna.isDark) AuraBackground(BrandAura, Modifier.fillMaxSize())
            content()
        }
    }

    private fun homeUi(tab: HomeTab = HomeTab.ForYou) = HomeUi(tab = tab, forYou = Load.Ready(sections), userName = "Алексей", isGuest = false)

    @Composable
    private fun Home(wave: WaveUi) = HomeContent(
        ui = homeUi(), wave = wave, actions = ItemActions.None, onTab = {}, onRefresh = {}, onRetry = {},
        onWavePlay = {}, onWaveSettings = {}, onQuick = {}, onProfile = {}, onMood = {}, hour = 19,
    )

    @Test fun home() = shot("home") {
        Frame(Tab.Home, mini = false) { Home(WaveUi(settings = WaveSettings(WaveActivity.ROAD, mood = WaveMood.CALM))) }
    }

    @Test fun homeWavePlaying() = shot("home_playing") {
        Frame(Tab.Home, mini = true) {
            Home(WaveUi(settings = WaveSettings(WaveActivity.WORK, WaveCharacter.DISCOVER), active = true, playing = true, trackTitle = "Midnight Current", trackArtist = "Lumen Drift"))
        }
    }

    // Сравнение тем: «Аура» (свечение фона) и «Светлая».
    @Test fun auraHome() = shot("aura_home", ThemeMode.AURA) {
        Frame(Tab.Home, mini = true) {
            Home(WaveUi(settings = WaveSettings(WaveActivity.WORK, WaveCharacter.DISCOVER), active = true, playing = true, trackTitle = "Midnight Current", trackArtist = "Lumen Drift"))
        }
    }

    @Test fun auraPlayer() = shot("aura_player", ThemeMode.AURA) { FullPlayerContent(playerUi, PlayerCallbacks()) }

    @Test fun lightHome() = shot("light_home", ThemeMode.LIGHT) {
        Frame(Tab.Home, mini = true) {
            Home(WaveUi(settings = WaveSettings(WaveActivity.ROAD, mood = WaveMood.CALM)))
        }
    }

    @Test fun lightPlayer() = shot("light_player", ThemeMode.LIGHT) { FullPlayerContent(playerUi, PlayerCallbacks()) }

    @Test fun homeLoading() = shot("home_loading") {
        Frame(Tab.Home, mini = false) {
            HomeContent(
                ui = HomeUi(userName = "Алексей", isGuest = false), wave = WaveUi(), actions = ItemActions.None, onTab = {}, onRefresh = {}, onRetry = {},
                onWavePlay = {}, onWaveSettings = {}, onQuick = {}, onProfile = {}, onMood = {}, hour = 9,
            )
        }
    }

    @Test fun homeTrendsLight() = shot("home_trends_light", ThemeMode.LIGHT) {
        Frame(Tab.Home, mini = false) {
            HomeContent(
                ui = HomeUi(tab = HomeTab.Trends, forYou = Load.Ready(sections), trends = Load.Ready(com.volna.music.ui.screens.home.TrendsData(DemoData.moods, sections.take(2))), userName = "Алексей", isGuest = false),
                wave = WaveUi(), actions = ItemActions.None, onTab = {}, onRefresh = {}, onRetry = {},
                onWavePlay = {}, onWaveSettings = {}, onQuick = {}, onProfile = {}, onMood = {}, hour = 12,
            )
        }
    }

    @Test fun player() = shot("player") { FullPlayerContent(playerUi, PlayerCallbacks()) }

    @Test fun playerAlbum() = shot("player_album") {
        FullPlayerContent(
            playerUi.copy(
                isWave = false, source = QueueSource.Album("al1"), track = tracks[10], currentIndex = 3, like = LikeStatus.NONE, shuffle = true,
                repeat = RepeatMode.ALL, sleepRemainingMs = 600_000, positionMs = 41_000, durationMs = 204_000,
                streamTech = StreamTech("aac", 128, 44_100), audioOutput = AudioOutput("Динамик телефона", AudioOutputKind.SPEAKER),
            ),
            PlayerCallbacks(),
        )
    }

    /** Шторка поверх затемнённого экрана — как ModalBottomSheet в приложении. */
    @Composable
    private fun SheetFrame(topGap: androidx.compose.ui.unit.Dp, color: Color = Color(0xFF0E0E10), background: @Composable () -> Unit, content: @Composable () -> Unit) {
        Box(Modifier.fillMaxSize()) {
            background()
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)))
            Box(Modifier.fillMaxSize().padding(top = topGap), contentAlignment = Alignment.BottomCenter) {
                Surface(Modifier.fillMaxWidth(), color = color, shape = SheetShape) {
                    Column {
                        Box(Modifier.padding(top = 10.dp, bottom = 6.dp).align(Alignment.CenterHorizontally).size(width = 36.dp, height = 4.dp).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = 0.3f)))
                        content()
                    }
                }
            }
        }
    }

    @Test fun waveSettings() = shot("wave_settings") {
        SheetFrame(topGap = 28.dp, background = { Frame(Tab.Home, mini = true) { Home(WaveUi(settings = WaveSettings(WaveActivity.ROAD, mood = WaveMood.CALM))) } }) {
            WaveSettingsContent(
                WaveSettings(WaveActivity.ROAD, WaveCharacter.DISCOVER, WaveMood.CALM, null), {}, {}, {},
                Modifier.padding(top = 4.dp),
            )
        }
    }

    @Test fun queue() = shot("queue") {
        SheetFrame(topGap = 70.dp, background = { FullPlayerContent(playerUi, PlayerCallbacks()) }) {
            QueueSheetContent(playerUi, {}, {}, { _, _ -> }, {})
        }
    }

    @Test fun lyrics() = shot("lyrics") {
        val lines = listOf(
            "Город засыпает у воды", "Свет фонарей плывёт по волне", "Ты говоришь: «Останься здесь»", "Я слушаю, как дышит море",
            "Пусть эта ночь не кончится", "Пусть тянется, как прилив", "Мы — только отражение огней", "На тёмной глади, на тёмной глади",
        )
        val ui = playerUi.copy(positionMs = 14_000)
        SheetFrame(
            topGap = 70.dp, color = Color(0xFF1B1024),
            background = { FullPlayerContent(playerUi, PlayerCallbacks()) },
        ) {
            LyricsSheetContent(ui, LyricsUi.Ready(Lyrics(lines.joinToString("\n"), "LRCLIB", lines.mapIndexed { i, t -> LyricLine(i * 5_000L, t) })), {}, {})
        }
    }

    private fun search(ui: SearchUi) = @Composable {
        Frame(Tab.Search, mini = false) {
            SearchContent(
                ui, ItemActions.None, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
            )
        }
    }

    @Test fun searchIdle() = shot("search") {
        search(SearchUi(history = listOf("lumen drift", "северный берег", "спокойный джаз"), moods = Load.Ready(DemoData.moods))).invoke()
    }

    @Test fun searchResults() = shot("search_results") {
        search(
            SearchUi(
                query = "lumen", submitted = "lumen",
                results = Load.Ready(
                    listOf(
                        Section("Артисты", null, listOf(BrowseItem.ArtistItem(DemoData.artists[1]))),
                        Section("Треки", null, DemoData.trackItems(2, 5)),
                        Section("Альбомы", null, DemoData.albums.take(2).map { BrowseItem.AlbumItem(it) }),
                    ),
                ),
            ),
        ).invoke()
    }

    private val collectionBase get() = CollectionUi(
        guest = false, likedCount = 312,
        playlists = Load.Ready(DemoData.playlists), albums = Load.Ready(DemoData.albums),
        artists = Load.Ready(DemoData.artists.take(5)),
    )

    @Composable
    private fun Collection(ui: CollectionUi) = Frame(Tab.Collection, mini = false) {
        CollectionContent(ui, null, false, ItemActions.None, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
    }

    @Test fun collection() = shot("collection") { Collection(collectionBase) }

    @Test fun collectionDownloads() = shot("collection_downloads") {
        Collection(
            collectionBase.copy(
                tab = CollectionTab.Downloads, usedBytes = 184L * 1024 * 1024, limitMb = 1024,
                downloads = tracks.take(4).mapIndexed { i, t ->
                    DownloadItem(t, if (i == 3) DownloadStatus.DOWNLOADING else DownloadStatus.DONE, if (i == 3) 0.45f else 1f, 5_400_000L * (i + 1), AudioQuality.HIGH)
                },
            ),
        )
    }

    @Test fun collectionGuest() = shot("collection_guest") {
        Collection(CollectionUi(guest = true, tab = CollectionTab.Playlists))
    }

    private val settingsUi = SettingsUi(
        settings = AppSettings(downloadQuality = null, storageLimitMb = 2048, autoDownloadLiked = true),
        auth = AuthState.LoggedIn(Account("Алексей Морозов", "alexey@example.com")),
        usedBytes = 184L * 1024 * 1024,
    )

    @Test fun settings() = shot("settings") {
        Frame(Tab.Profile, mini = false) { SettingsContent(settingsUi, {}, {}, {}, {}, {}, {}, {}, {}, {}) }
    }

    @Test fun settingsLight() = shot("settings_light", ThemeMode.LIGHT) {
        Frame(Tab.Profile, mini = false) { SettingsContent(settingsUi.copy(auth = AuthState.Guest), {}, {}, {}, {}, {}, {}, {}, {}, {}) }
    }

    @Test fun onboarding() = shot("onboarding") {
        OnboardingContent(
            OnboardingUi(artists = Load.Ready(DemoData.artists), selected = DemoData.artists.take(3)),
            {}, {}, {}, {}, {}, {},
        )
    }

    @Test fun album() = shot("album") {
        AuraScreen {
        TracksDetailScreen(
            title = "Приливы и отливы", topBarTitle = "Приливы и отливы", coverUrl = null,
            subtitle = "Северный Берег", meta = "Альбом · 2019 · 9 треков · 31 мин",
            load = Load.Ready(tracks.take(9)), onBack = {}, onPlay = {}, onShuffle = {}, onDownload = {},
            onTrackMenu = {}, onRetry = {}, currentVideoId = tracks[2].videoId, isPlaying = true,
            downloads = mapOf(tracks[1].videoId to DownloadItem(tracks[1], DownloadStatus.DONE, 1f, 1, AudioQuality.HIGH)),
            overflow = listOf(OverflowAction("Поделиться") {}),
        )
        }
    }

    @Test fun artist() = shot("artist") {
        AuraScreen {
        ArtistContent(
            state = Load.Ready(
                Artist(
                    "a1", "Северный Берег", null, "Электронные текстуры и живой вокал — музыка для долгих вечеров.", "1,2 млн слушателей",
                    listOf(
                        Section("Популярное", null, DemoData.trackItems(0, 5)),
                        Section("Альбомы", null, DemoData.albums.map { BrowseItem.AlbumItem(it) }, BrowseEndpoint("x")),
                    ),
                ),
            ),
            currentVideoId = null, isPlaying = false, onBack = {}, onRetry = {}, onPlay = {}, onWave = {},
            onTrack = { _, _ -> }, onTrackMenu = {}, itemActions = ItemActions.None,
        )
        }
    }
}
