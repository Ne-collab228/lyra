package com.volna.music.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.volna.music.data.stats.PeriodKind
import com.volna.music.data.stats.StatsAggregator
import com.volna.music.data.stats.StatsFixtures
import com.volna.music.data.stats.StatsPeriod
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.BrowseEndpoint
import com.volna.music.domain.model.Section
import com.volna.music.domain.ThemeMode
import com.volna.music.domain.WaveSettings
import com.volna.music.domain.WaveActivity
import com.volna.music.domain.WaveMood
import com.volna.music.ui.components.AuraBackground
import com.volna.music.ui.components.BottomChromeScrim
import com.volna.music.ui.components.BrandAura
import com.volna.music.ui.components.ItemActions
import com.volna.music.ui.components.Load
import com.volna.music.ui.components.LocalChromeBottomPadding
import com.volna.music.ui.components.LocalWaveFrozenTime
import com.volna.music.ui.components.LocalWaveRenderMode
import com.volna.music.ui.components.MotionSeen
import com.volna.music.ui.components.WaveRenderMode
import com.volna.music.ui.di.DemoData
import com.volna.music.ui.navigation.Tab
import com.volna.music.ui.navigation.VolnaNavigationBar
import com.volna.music.ui.screens.home.HomeContent
import com.volna.music.ui.screens.home.HomeUi
import com.volna.music.ui.screens.home.WaveUi
import com.volna.music.ui.screens.stats.ActivityChart
import com.volna.music.ui.screens.stats.FeatureCard
import com.volna.music.ui.screens.stats.GenresCard
import com.volna.music.ui.screens.stats.MonthCard
import com.volna.music.ui.screens.stats.MonthCardUi
import com.volna.music.ui.screens.stats.StatsContent
import com.volna.music.ui.screens.stats.StatsUi
import com.volna.music.ui.screens.stats.TopArtistsCard
import com.volna.music.ui.screens.stats.TopTracksCard
import com.volna.music.ui.screens.stats.WaveCard
import com.volna.music.ui.theme.Dimens
import com.volna.music.ui.theme.LocalMotionEnabled
import com.volna.music.ui.theme.VolnaTheme
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate

/**
 * Скриншоты страницы «Статистика» и карточки «Ваш месяц» (docs/screenshots/) и кадры анимаций
 * (docs/screenshots/motion/stats_*.png). Данные — фейковые прослушивания, прогнанные через настоящий агрегатор.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xxhdpi")
class StatsShotsTest {
    @get:Rule val rule = createComposeRule()
    private val dir = File(System.getProperty("roborazzi.output.dir") ?: "build/screenshots")
    private val motionDir = File(dir, "motion")

    @Before fun reset() { MotionSeen.clear() }

    private val today = StatsFixtures.today
    private val listens = StatsFixtures.demoListens()
    private val events = StatsFixtures.demoWaveEvents()
    private val first = LocalDate.of(2026, 10, 12)

    private fun report(kind: PeriodKind) =
        StatsAggregator.aggregate(StatsPeriod.current(kind, today), listens, events, StatsFixtures.zone, today, genres = demoGenres)

    private val demoGenres = listens.flatMap { it.artists }.map { com.volna.music.data.stats.ArtistNames.key(it.name) }.distinct()
        .withIndex().associate { (i, k) -> k to listOf("Hip-Hop/Rap", "Rock", "Pop", "Electronic", "Alternative")[i % 5] as String? }

    private fun ui(kind: PeriodKind = PeriodKind.MONTH, any: Boolean = true, empty: Boolean = false) = StatsUi(
        period = StatsPeriod.current(kind, today),
        report = if (empty) StatsAggregator.aggregate(StatsPeriod.current(kind, today), emptyList(), emptyList(), StatsFixtures.zone, today) else report(kind),
        hasAnyData = any, firstDate = first, today = today,
    )

    /** [motion] = false: анимации выключены (как «Удалить анимации» в системе) — статичные скриншоты без гонок со временем. */
    private fun setContent(theme: ThemeMode = ThemeMode.BLACK, motion: Boolean = false, content: @Composable () -> Unit) {
        rule.setContent {
            CompositionLocalProvider(LocalWaveRenderMode provides WaveRenderMode.Canvas, LocalWaveFrozenTime provides 2.4f, LocalMotionEnabled provides motion) {
                VolnaTheme(theme) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() } }
            }
        }
    }

    @Composable
    private fun Frame(content: @Composable () -> Unit) {
        val bottom = Dimens.NavBarHeight
        Box(Modifier.fillMaxSize()) {
            CompositionLocalProvider(LocalChromeBottomPadding provides bottom) {
                content()
                BottomChromeScrim(bottom)
                Column(Modifier.align(Alignment.BottomCenter)) { VolnaNavigationBar(Tab.Collection, {}, waveActive = false) }
            }
        }
    }

    @Composable
    private fun Page(ui: StatsUi) = Frame { StatsContent(ui, {}, {}, {}, {}) }

    private fun shot(name: String, sub: File = dir) = rule.onRoot().captureRoboImage(File(sub, "$name.png").path)

    // ───────── страница ─────────

    @Test fun stats() {
        setContent { Page(ui()) }
        rule.waitForIdle()
        shot("stats")
    }

    /** Вся страница целиком: тест на «высоком экране» (прокрутка в Robolectric не перерисовывает кадр для снимка). */
    @Config(sdk = [35], qualifiers = "w393dp-h3300dp-xhdpi")
    @Test fun statsFullPage() {
        setContent { Page(ui()) }
        rule.waitForIdle()
        shot("stats_full")
    }

    @Test fun statsWeek() {
        setContent { Page(ui(PeriodKind.WEEK)) }
        rule.waitForIdle()
        shot("stats_week")
    }

    @Test fun statsYear() {
        setContent { Page(ui(PeriodKind.YEAR)) }
        rule.waitForIdle()
        shot("stats_year")
    }

    @Test fun statsEmpty() {
        setContent { Page(ui(any = false, empty = true)) }
        rule.waitForIdle()
        shot("stats_empty")
    }

    @Test fun statsEmptyPeriod() {
        setContent { Page(ui(any = true, empty = true)) }
        rule.waitForIdle()
        shot("stats_empty_period")
    }

    // ───────── карточка «Ваш месяц» ─────────

    private val monthUi get() = report(PeriodKind.MONTH).let { r ->
        MonthCardUi("Декабрь", r.totalPlayedMs, r.plays, r.artistOfPeriod?.name, null)
    }

    @Test fun monthCard() {
        setContent {
            Column(Modifier.padding(16.dp)) {
                MonthCard(monthUi, {})
                Box(Modifier.padding(top = 16.dp)) { MonthCard(MonthCardUi("Декабрь", 0, 0, null, null), {}) }
            }
        }
        rule.waitForIdle()
        shot("stats_month_card")
    }

    @Test fun homeWithMonthCard() {
        val sections = listOf(
            Section("Слушать снова", null, DemoData.trackItems(0, 8), BrowseEndpoint("x")),
            Section("Подборки для вас", "Собрали по вашему вкусу", DemoData.playlists.map { BrowseItem.PlaylistItem(it) }, BrowseEndpoint("x")),
        )
        setContent {
            Box(Modifier.fillMaxSize()) {
                AuraBackground(BrandAura, Modifier.fillMaxSize())
                CompositionLocalProvider(LocalChromeBottomPadding provides Dimens.NavBarHeight) {
                    HomeContent(
                        ui = HomeUi(forYou = Load.Ready(sections), userName = "Алексей", isGuest = false),
                        wave = WaveUi(settings = WaveSettings(WaveActivity.ROAD, mood = WaveMood.CALM)),
                        actions = ItemActions.None, onTab = {}, onRefresh = {}, onRetry = {}, onWavePlay = {}, onWaveSettings = {},
                        onQuick = {}, onProfile = {}, onMood = {}, hour = 19, month = monthUi, onOpenStats = {},
                    )
                    BottomChromeScrim(Dimens.NavBarHeight)
                    Column(Modifier.align(Alignment.BottomCenter)) { VolnaNavigationBar(Tab.Home, {}, waveActive = false) }
                }
            }
        }
        rule.waitForIdle()
        shot("home_month_card")
    }

    // ───────── кадры анимации: верх страницы по часам Compose ─────────

    @Test fun motionTop() {
        rule.mainClock.autoAdvance = false
        setContent(motion = true) { Page(ui()) }
        rule.mainClock.advanceTimeByFrame()
        shot("stats_1_t0", motionDir)
        listOf(150L to "stats_2_t150", 250L to "stats_3_t400", 400L to "stats_4_t800", 1600L to "stats_5_done").forEach { (ms, name) ->
            rule.mainClock.advanceTimeBy(ms)
            shot(name, motionDir)
        }
    }

    @Test fun motionPeriodSwitch() {
        // переключение «Месяц» → «Год»: язычок съезжает, график и счётчики растут заново
        val kind = androidx.compose.runtime.mutableStateOf(PeriodKind.MONTH)
        setContent(motion = true) { Page(ui(kind.value)) }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        rule.runOnIdle { kind.value = PeriodKind.YEAR }
        rule.mainClock.advanceTimeByFrame()
        listOf(120L to "stats_switch_1", 200L to "stats_switch_2", 900L to "stats_switch_3").forEach { (ms, name) ->
            rule.mainClock.advanceTimeBy(ms)
            shot(name, motionDir)
        }
    }

    // ───────── кадры анимации: блоки ниже по странице при фиксированном прогрессе ─────────

    private fun block(name: String, p: Float, content: @Composable (State<Float>) -> Unit) {
        val reveal = mutableFloatStateOf(p)
        setContent { Box(Modifier.fillMaxSize().padding(16.dp)) { content(reveal) } }
        rule.waitForIdle()
        shot(name, motionDir)
    }

    private val r get() = report(PeriodKind.MONTH)

    @Test fun chartGrowth() {
        block("stats_chart_p20", 0.2f) { p -> ActivityChart(r.buckets, p, null, {}, Modifier.padding(top = 40.dp)) }
    }

    @Test fun chartGrowthMid() = block("stats_chart_p55", 0.55f) { p -> ActivityChart(r.buckets, p, null, {}, Modifier.padding(top = 40.dp)) }

    @Test fun listsGrowth() = block("stats_lists_p40", 0.4f) { p -> Column { TopArtistsCard(r.topArtists.take(5), p) } }

    @Test fun wavePanelGrowth() = block("stats_wave_p35", 0.35f) { p -> WaveCard(r.wave, p) }

    @Test fun featureCardGrowth() = block("stats_feature_p30", 0.3f) { p ->
        FeatureCard("ИСПОЛНИТЕЛЬ МЕСЯЦА", r.artistOfPeriod!!.name, "Чаще всего: ${r.artistOfPeriod!!.topTrackTitle}", "9 ч 3 мин", "85 прослушиваний", null, "x", true, p)
    }

    @Test fun periodPickerOpens() {
        setContent { Page(ui()) }
        rule.waitForIdle()
        rule.onNodeWithText("Декабрь 2026").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Выберите месяц").assertExists()
        shot("stats_picker")
    }

    @Test fun genresCardRenders() = block("stats_genres", 1f) { p -> GenresCard(r, p) }

    @Test fun topTracksRenders() = block("stats_tracks", 1f) { p -> TopTracksCard(r.topTracks.take(4), p) }
}
