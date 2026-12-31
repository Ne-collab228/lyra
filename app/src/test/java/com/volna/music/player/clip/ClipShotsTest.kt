package com.volna.music.player.clip

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.volna.music.domain.model.LyricLine
import com.volna.music.domain.model.Lyrics
import com.volna.music.ui.screens.player.LyricsSheet
import com.volna.music.ui.screens.player.LyricsUi
import com.volna.music.ui.screens.player.underLyrics
import com.volna.music.domain.AudioOutput
import com.volna.music.domain.AudioOutputKind
import com.volna.music.domain.model.BrowseEndpoint
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.NoClips
import com.volna.music.domain.QueueSource
import com.volna.music.domain.model.Section
import com.volna.music.domain.StreamTech
import com.volna.music.domain.ThemeMode
import com.volna.music.domain.model.LikeStatus
import com.volna.music.ui.components.AuraBackground
import com.volna.music.ui.components.BottomChromeScrim
import com.volna.music.ui.components.BrandAura
import com.volna.music.ui.components.ItemActions
import com.volna.music.ui.components.Load
import com.volna.music.ui.components.LocalChromeBottomPadding
import com.volna.music.ui.components.LocalClipReveal
import com.volna.music.ui.components.LocalWaveFrozenTime
import com.volna.music.ui.components.LocalWaveRenderMode
import com.volna.music.ui.components.WaveRenderMode
import com.volna.music.ui.di.DemoData
import com.volna.music.ui.navigation.PlayerSheetLayer
import com.volna.music.ui.navigation.Tab
import com.volna.music.ui.navigation.VolnaNavigationBar
import com.volna.music.ui.screens.home.HomeContent
import com.volna.music.ui.screens.home.HomeUi
import com.volna.music.ui.screens.home.WaveUi
import com.volna.music.ui.screens.player.FullPlayerContent
import com.volna.music.ui.screens.player.MiniPlayer
import com.volna.music.ui.screens.player.PlayerCallbacks
import com.volna.music.ui.screens.player.PlayerUi
import com.volna.music.ui.theme.Dimens
import com.volna.music.ui.theme.Motion
import com.volna.music.ui.theme.VolnaTheme
import com.volna.music.ui.theme.volna
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Читаемость поверх клипа: вместо видео — подставная картинка (белая как худший случай и тёмная).
 * Заодно: кадрирование TextureView и связь слоя клипа с жизненным циклом экрана.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xxhdpi")
class ClipShotsTest {
    @get:Rule val rule = createComposeRule()

    private val dir = File(System.getProperty("roborazzi.output.dir") ?: "build/screenshots")
    private fun shot(name: String) = rule.onRoot().captureRoboImage(File(dir, "$name.png").path)

    private val tracks = DemoData.tracks
    private val playerUi = PlayerUi(
        track = tracks[19], isPlaying = true, positionMs = 83_000, bufferedMs = 140_000, durationMs = 225_000,
        queue = listOf(tracks[8], tracks[15], tracks[19], tracks[10]), currentIndex = 2, source = QueueSource.Album("al"),
        like = LikeStatus.LIKE, streamTech = StreamTech("opus", 160, 48_000), audioOutput = AudioOutput("HOCO W35", AudioOutputKind.BLUETOOTH),
    )
    private val sections = listOf(
        Section("Слушать снова", null, DemoData.trackItems(0, 8), BrowseEndpoint("x")),
        Section("Подборки для вас", "Собрали по вашему вкусу", DemoData.playlists.map { BrowseItem.PlaylistItem(it) }, BrowseEndpoint("x")),
    )

    /** «Кадр клипа»: светлый — почти белый с пятнами, тёмный — ночная сцена с огнями. */
    @Composable
    private fun FakeClip(light: Boolean) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(if (light) Color.White else Color(0xFF0B1020))
            val spots = if (light) listOf(Color(0xFFFFF3C4), Color(0xFFD8ECFF), Color(0xFFFFE0EC))
            else listOf(Color(0xFFFFB347), Color(0xFF3D6BFF), Color(0xFFE0457A))
            spots.forEachIndexed { i, c ->
                drawCircle(c, radius = size.width * 0.34f, center = Offset(size.width * (0.2f + 0.3f * i), size.height * (0.25f + 0.25f * i)))
            }
        }
    }

    private fun content(theme: ThemeMode, content: @Composable () -> Unit) = rule.setContent {
        CompositionLocalProvider(LocalWaveRenderMode provides WaveRenderMode.Canvas, LocalWaveFrozenTime provides 2.4f) {
            VolnaTheme(theme) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() } }
        }
    }

    private fun player(name: String, light: Boolean, theme: ThemeMode = ThemeMode.BLACK) {
        content(theme) {
            Box(Modifier.fillMaxSize()) {
                ClipBackdrop({ 1f }, { 1f }, underScreens = MaterialTheme.volna.isDark) { FakeClip(light) }
                CompositionLocalProvider(LocalClipReveal provides { 1f }) { FullPlayerContent(playerUi, PlayerCallbacks()) }
            }
        }
        rule.waitForIdle()
        shot(name)
    }

    @Test fun playerOverWhiteClip() = player("clip_player_white", light = true)
    @Test fun playerOverDarkClip() = player("clip_player_dark", light = false)
    @Test fun playerOverWhiteClipLightTheme() = player("clip_player_white_light_theme", light = true, theme = ThemeMode.LIGHT)

    private val lyricLines = listOf(
        "Город засыпает, гаснут окна одно за одним", "Я иду по набережной, свет от фонарей такой тёплый",
        "Ты говорила, что вернёшься до рассвета", "Но рассвет пришёл, а ты осталась где-то там",
        "Тише, тише, ветер, не буди тишину", "Пусть она играет с нами в последнюю игру",
        "Мы были как две стрелки на одном циферблате", "Но каждый шёл по кругу и не видел другого",
    )
    private val lyrics = LyricsUi.Ready(
        Lyrics(lyricLines.joinToString("\n"), "Вымышленный текст для проверки", lyricLines.mapIndexed { i, t -> LyricLine(i * 30_000L, t) }),
    )

    /** Шторка текста поверх плеера с клипом: плеер под ней гаснет, клип виден. */
    @OptIn(ExperimentalRoborazziApi::class)
    private fun lyricsSheet(name: String, light: Boolean, theme: ThemeMode = ThemeMode.BLACK, seeks: MutableList<Long> = ArrayList()) {
        content(theme) {
            Box(Modifier.fillMaxSize()) {
                ClipBackdrop({ 1f }, { 1f }, underScreens = MaterialTheme.volna.isDark) { FakeClip(light) }
                CompositionLocalProvider(LocalClipReveal provides { 1f }) {
                    FullPlayerContent(playerUi, PlayerCallbacks(), Modifier.underLyrics(true))
                    LyricsSheet(playerUi, lyrics, onSeek = { seeks += it }, onRetry = {}, onDismiss = {})
                }
            }
        }
        rule.waitForIdle()
        captureScreenRoboImage(File(dir, "$name.png").path)
    }

    @Test fun lyricsOverWhiteClip() {
        val seeks = ArrayList<Long>()
        lyricsSheet("clip_lyrics_white", light = true, seeks = seeks)
        rule.onNodeWithText("Тише, тише, ветер, не буди тишину").performClick()
        assertEquals(listOf(120_000L), seeks)
    }

    @Test fun lyricsOverDarkClip() = lyricsSheet("clip_lyrics_dark", light = false)
    @Test fun lyricsOverWhiteClipLightTheme() = lyricsSheet("clip_lyrics_white_light_theme", light = true, theme = ThemeMode.LIGHT)

    /** Главная с мини-плеером и навигацией, как их складывает AppRoot: стекло без размытия. */
    @Composable
    private fun Screens(expansion: () -> Float) {
        val bottom = Dimens.NavBarHeight + Dimens.MiniPlayerHeight + Dimens.MiniPlayerGap
        CompositionLocalProvider(LocalChromeBottomPadding provides bottom) {
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = screensAlpha(1f, expansion()) }) {
                AuraBackground(BrandAura, Modifier.fillMaxSize(), reveal = { 1f })
                HomeContent(
                    ui = HomeUi(forYou = Load.Ready(sections), userName = "Алексей", isGuest = false), wave = WaveUi(),
                    actions = ItemActions.None, onTab = {}, onRefresh = {}, onRetry = {}, onWavePlay = {}, onWaveSettings = {},
                    onQuick = {}, onProfile = {}, onMood = {}, hour = 19,
                )
                BottomChromeScrim(bottom)
                Column(Modifier.align(Alignment.BottomCenter)) {
                    MiniPlayer(playerUi, {}, {}, {}, {}, {}, Modifier.padding(bottom = Dimens.MiniPlayerGap))
                    VolnaNavigationBar(Tab.Home, {}, waveActive = false)
                }
            }
        }
    }

    private fun home(name: String, light: Boolean) {
        content(ThemeMode.BLACK) {
            Box(Modifier.fillMaxSize()) {
                ClipBackdrop({ 1f }, { 0f }, underScreens = true) { FakeClip(light) }
                Screens { 0f }
            }
        }
        rule.waitForIdle()
        shot(name)
    }

    @Test fun homeOverWhiteClip() = home("clip_home_white", light = true)
    @Test fun homeOverDarkClip() = home("clip_home_dark", light = false)

    @Test fun playerExpandsOverTheSameClip() {
        val expansion = Animatable(0f)
        rule.mainClock.autoAdvance = false
        content(ThemeMode.BLACK) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                ClipBackdrop({ 1f }, { expansion.value }, underScreens = true) { FakeClip(light = false) }
                Screens { expansion.value }
                LaunchedEffect(Unit) { expansion.animateTo(1f, Motion.playerOpen()) }
                PlayerSheetLayer(expansion, 0.dp, playerUi.track, true, {}, {}, clipReveal = { 1f }) { exp, coverAlpha ->
                    CompositionLocalProvider(LocalClipReveal provides { 1f }) {
                        FullPlayerContent(playerUi, PlayerCallbacks(), expansion = exp, coverAlpha = coverAlpha)
                    }
                }
            }
        }
        rule.mainClock.advanceTimeByFrame()
        listOf(64L, 80L, 600L).forEachIndexed { i, ms ->
            rule.mainClock.advanceTimeBy(ms)
            shot("clip_expand_${i + 1}")
        }
    }

    /** Цвет точки экрана по настоящему кадру (Roborazzi пишет PNG, читаем его обратно). */
    private fun pixel(x: Float, y: Float): android.graphics.Color {
        rule.waitForIdle()
        val file = File.createTempFile("clip-pixel", ".png").apply { deleteOnExit() }
        rule.onRoot().captureRoboImage(file.path)
        val bitmap = android.graphics.BitmapFactory.decodeFile(file.path)
        return android.graphics.Color.valueOf(bitmap.getPixel((bitmap.width * x).toInt(), (bitmap.height * y).toInt()))
    }

    private fun isClip(c: android.graphics.Color) = c.green() > 0.6f && c.red() < 0.15f && c.blue() < 0.15f

    /** Плеер над сплошным зелёным «клипом»: где видно зелёное, там обложки нет. */
    private fun coverContent(
        reveal: () -> Float, desktop: Boolean = false, ui: PlayerUi = playerUi, callbacks: PlayerCallbacks = PlayerCallbacks(),
    ) =
        content(ThemeMode.BLACK) {
            Box(Modifier.fillMaxSize()) {
                ClipBackdrop(reveal, { 1f }, underScreens = true) { Canvas(Modifier.fillMaxSize()) { drawRect(Color.Green) } }
                CompositionLocalProvider(LocalClipReveal provides reveal, com.volna.music.ui.LocalDesktopUi provides desktop) {
                    FullPlayerContent(ui, callbacks)
                }
            }
        }

    @Test fun coverGivesTheScreenToTheClipAndComesBack() {
        val reveal = mutableFloatStateOf(0f)
        coverContent({ reveal.floatValue })
        val cover = pixel(0.5f, 0.25f)
        assertFalse("без клипа — обложка", isClip(cover))

        rule.runOnIdle { reveal.floatValue = 1f }
        for (y in listOf(0.12f, 0.25f, 0.38f)) assertTrue("клип виден на месте обложки, y=$y", isClip(pixel(0.5f, y)))

        rule.runOnIdle { reveal.floatValue = 0f } // клип пропал или кончился
        assertEquals("обложка вернулась", cover, pixel(0.5f, 0.25f))
    }

    @Test fun coverStaysInTheWindowsLayout() {
        coverContent({ 1f }, desktop = true)
        assertFalse(isClip(pixel(0.5f, 0.25f)))
    }

    @Test fun gesturesOnTheHiddenCoverStillWork() {
        val skipped = ArrayList<Int>()
        var likes = 0
        coverContent({ 1f }, ui = playerUi.copy(like = LikeStatus.NONE), callbacks = PlayerCallbacks(skipTo = { skipped += it }, like = { likes++ }))
        rule.waitForIdle()
        rule.onRoot().performTouchInput { doubleClick(Offset(width * 0.5f, height * 0.25f)) }
        rule.waitForIdle()
        assertEquals("двойное касание по месту обложки", 1, likes)
        rule.onRoot().performTouchInput { swipe(Offset(width * 0.9f, height * 0.25f), Offset(width * 0.05f, height * 0.25f), 200) }
        rule.waitForIdle()
        assertEquals("свайп по месту обложки листает трек", listOf(playerUi.currentIndex + 1), skipped)
    }

    @Test fun textureViewKeepsProportions() {
        val view = ClipTextureView(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        view.layout(0, 0, 1080, 2400)
        view.videoSize = ClipVideoSize(1280, 720)
        val values = FloatArray(9).also { view.getTransform(null).getValues(it) }
        assertEquals(coverScale(1080, 2400, 1280, 720).first, values[android.graphics.Matrix.MSCALE_X], 1e-3f)
        assertEquals(1f, values[android.graphics.Matrix.MSCALE_Y], 1e-3f)
    }

    @Test fun screenOffAndOnReachTheClipImmediately() {
        val context: android.content.Context = androidx.test.core.app.ApplicationProvider.getApplicationContext()
        val power = org.robolectric.Shadows.shadowOf(context.getSystemService(android.os.PowerManager::class.java))
        fun broadcast(action: String) {
            context.sendBroadcast(android.content.Intent(action))
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }
        val seen = ArrayList<Boolean>()
        power.turnScreenOn(true)
        val stop = watchScreen(context) { seen += it }
        broadcast(android.content.Intent.ACTION_SCREEN_OFF)
        broadcast(android.content.Intent.ACTION_SCREEN_ON)
        assertEquals(listOf(true, false, true), seen)
        stop()
        broadcast(android.content.Intent.ACTION_SCREEN_OFF)
        assertEquals("после отписки тишина", 3, seen.size)
    }

    @Test fun screenTellsTheControllerWhenItIsVisible() {
        val controller = ClipController(
            NoClips,
            object : ClipAudio {
                override val audioPositionMs = 0L
                override val audioAdvancing = false
                override val audioBufferedAheadMs = 0L
                override val audioFullyBuffered = false
            },
            object : ClipEngine {
                override fun createPlayer(holdLoading: () -> Boolean) = error("клипа нет")
                override fun mediaSource(stream: com.volna.music.domain.ClipStream) = error("клипа нет")
            },
            kotlinx.coroutines.CoroutineScope(Dispatchers.Unconfined), androidx.media3.common.util.Clock.DEFAULT,
            android.os.Looper.getMainLooper(),
        )
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        rule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) { rememberClipReveal(controller, surfaceVisible = true) }
        }
        rule.waitForIdle()
        assertFalse(controller.conditions.foreground)
        assertTrue(controller.conditions.surfaceVisible)
        rule.runOnIdle { owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START) }
        rule.waitForIdle()
        assertTrue(controller.conditions.foreground)
        rule.runOnIdle { owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP) } // свернули или погасили экран
        assertFalse(controller.conditions.foreground)
    }
}
