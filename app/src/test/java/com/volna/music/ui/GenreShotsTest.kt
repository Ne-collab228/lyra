package com.volna.music.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.volna.music.data.stats.PeriodKind
import com.volna.music.data.stats.StatsPeriod
import com.volna.music.data.stats.StatsReport
import com.volna.music.data.stats.TagStat
import com.volna.music.domain.AppSettings
import com.volna.music.domain.GenreConsent
import com.volna.music.domain.SettingsRepository
import com.volna.music.domain.ThemeMode
import com.volna.music.ui.season.LaunchPrompts
import com.volna.music.ui.season.SeasonViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import com.volna.music.ui.components.LocalWaveFrozenTime
import com.volna.music.ui.screens.stats.GenresCard
import com.volna.music.ui.season.GenrePrompt
import com.volna.music.ui.theme.LocalMotionEnabled
import com.volna.music.ui.theme.VolnaTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate

/** Карточка жанров и вопрос о согласии на телефоне; кадры ложатся в build/frames/genres. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xxhdpi")
class GenreShotsTest {
    @get:Rule val rule = createComposeRule()

    private fun show(content: @Composable () -> Unit) {
        rule.setContent {
            CompositionLocalProvider(LocalWaveFrozenTime provides 2.4f, LocalMotionEnabled provides false) {
                VolnaTheme(ThemeMode.BLACK) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() } }
            }
        }
        rule.waitForIdle()
    }

    private fun shot(name: String) =
        rule.onRoot().captureRoboImage(File("build/frames/genres").apply { mkdirs() }.resolve("$name.png").path)

    private val h = 3_600_000L
    private val period = StatsPeriod.current(PeriodKind.MONTH, LocalDate.of(2026, 12, 31))
    private fun genre(label: String, ms: Long) = TagStat("genre:$label", label, ms, 1)
    private val moods = listOf(TagStat("mood:calm", "Спокойное", 3 * h, 1), TagStat("mood:energetic", "Энергичное", 2 * h, 1))
    private val full = StatsReport(
        period, totalPlayedMs = 40 * h, genresEnabled = true, genreCoveredMs = 34 * h, genrePendingMs = 0, topMoods = moods,
        topGenres = listOf(
            genre("Хип-хоп", 18 * h), genre("Рок", 7 * h), genre("Поп", 4 * h), genre("Электроника", 3 * h), genre("Метал", h), genre("R&B", h),
        ),
    )
    private val few = StatsReport(
        period, totalPlayedMs = 40 * h, genresEnabled = true, genreCoveredMs = 2 * h, genrePendingMs = 36 * h, topMoods = moods,
        topGenres = listOf(genre("Хип-хоп", h + h / 2), genre("Рок", h / 2)),
    )

    private fun card(name: String, report: StatsReport, onEnable: () -> Unit = {}) = show {
        Box(Modifier.padding(16.dp)) { GenresCard(report, mutableFloatStateOf(1f), onEnable = onEnable) }
    }.also { shot("phone-card-$name") }

    @Test fun cardFull() {
        card("full", full)
        rule.onNodeWithText("Учтено 85 % времени · жанры по данным Apple Music (iTunes Search)").assertExists()
    }

    @Test fun cardFew() {
        card("few", few)
        rule.onNodeWithText("Жанры ещё определяются.").assertExists()
    }

    @Test fun cardOff() {
        var enabled = 0
        card("off", StatsReport(period, totalPlayedMs = 40 * h, topMoods = moods)) { enabled++ }
        rule.onNodeWithText("Настроение").assertExists()
        rule.onNodeWithText("Включить жанры").performClick()
        assertEquals(1, enabled)
    }

    @Test fun prompt() {
        val answers = mutableListOf<Boolean>()
        show { GenrePrompt({ answers += it }, {}) }
        shot("phone-prompt")
        rule.onNodeWithText("Не нужно").performClick()
        rule.onNodeWithText("Определять жанры").performClick()
        assertEquals(listOf(false, true), answers)
    }

    @Test fun closedWithoutAnswerAsksAgainNextLaunchOnly() {
        val repo = object : SettingsRepository {
            override val settings = MutableStateFlow(AppSettings(onboardingDone = true, tourDone = true, newYearAsked = true))
            override suspend fun update(transform: (AppSettings) -> AppSettings) { settings.value = transform(settings.value) }
        }
        var launch by mutableStateOf(SeasonViewModel(repo))
        var busy by mutableStateOf(true)
        show { key(launch) { LaunchPrompts(busy, vm = launch) } }
        // играет полный плеер: не спрашиваем и показ не считаем
        rule.onNodeWithText("Определять жанры").assertDoesNotExist()
        assertEquals(0, repo.settings.value.genreAsks)
        busy = false
        for (shown in 1..2) {
            rule.onNodeWithText("Определять жанры").assertExists()
            assertEquals(shown, repo.settings.value.genreAsks)
            launch.dismissGenres()
            rule.onNodeWithText("Определять жанры").assertDoesNotExist()
            launch = SeasonViewModel(repo)
            rule.waitForIdle()
        }
        rule.onNodeWithText("Определять жанры").assertDoesNotExist()
        assertEquals(GenreConsent.NOT_ASKED, repo.settings.value.genreConsent)
    }

    @Test @Config(qualifiers = "w360dp-h640dp-xhdpi") fun promptSmall() {
        show { GenrePrompt({}, {}) }
        shot("phone-prompt-small")
    }
}
