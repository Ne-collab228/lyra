@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package com.volna.music.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.volna.music.desktop.di.AppContainer
import com.volna.music.desktop.ui.LocalDesktopContainer
import com.volna.music.data.stats.PeriodKind
import com.volna.music.desktop.ui.BackDispatcher
import com.volna.music.desktop.ui.LocalBackDispatcher
import com.volna.music.data.stats.StatsPeriod
import com.volna.music.data.stats.StatsReport
import com.volna.music.data.stats.TagStat
import com.volna.music.domain.ThemeMode
import com.volna.music.ui.screens.stats.GenresCard
import com.volna.music.ui.season.GenrePrompt
import com.volna.music.ui.theme.LocalMotionEnabled
import com.volna.music.ui.theme.VolnaTheme
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Test
import java.io.File
import java.time.LocalDate
import javax.swing.SwingUtilities

/** Карточка жанров и вопрос о согласии на ПК; кадры ложатся в build/frames/genres. */
class GenreDesktopTest {
    private lateinit var container: AppContainer

    private fun shot(name: String, w: Int, h: Int, content: @Composable () -> Unit) = SwingUtilities.invokeAndWait {
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
            override val lifecycle: Lifecycle get() = registry
        }
        val scene = ImageComposeScene(w, h, Density(1.25f)) {
            CompositionLocalProvider(
                LocalMotionEnabled provides false, LocalBackDispatcher provides BackDispatcher(), LocalLifecycleOwner provides owner,
                LocalDesktopContainer provides container, LocalContext provides container.context,
            ) {
                VolnaTheme(ThemeMode.BLACK) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() } }
            }
        }
        try {
            var t = 0L
            repeat(30) { t += 50_000_000L; scene.render(t) }
            val png = scene.render(t + 50_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes
            File("build/frames/genres").apply { mkdirs() }.resolve("$name.png").writeBytes(png)
        } finally {
            scene.close()
        }
    }

    private val h = 3_600_000L
    private val period = StatsPeriod.current(PeriodKind.MONTH, LocalDate.of(2026, 12, 31))
    private fun genre(label: String, ms: Long) = TagStat("genre:$label", label, ms, 1)
    private val moods = listOf(TagStat("mood:calm", "Спокойное", 3 * h, 1), TagStat("mood:energetic", "Энергичное", 2 * h, 1))

    private fun card(name: String, report: StatsReport) = shot("pc-card-$name", 1200, 700) {
        Box(Modifier.padding(24.dp).width(900.dp)) { GenresCard(report, mutableFloatStateOf(1f)) }
    }

    @Test(timeout = 120_000) fun frames() {
        System.setProperty("lyra.demo", "guest")
        System.setProperty("lyra.audio", "null")
        container = AppContainer()
        card("full", StatsReport(
            period, totalPlayedMs = 40 * h, genresEnabled = true, genreCoveredMs = 34 * h, topMoods = moods,
            topGenres = listOf(genre("Хип-хоп", 18 * h), genre("Рок", 7 * h), genre("Поп", 4 * h), genre("Электроника", 3 * h), genre("Метал", h), genre("R&B", h)),
        ))
        card("few", StatsReport(
            period, totalPlayedMs = 40 * h, genresEnabled = true, genreCoveredMs = 2 * h, genrePendingMs = 36 * h, topMoods = moods,
            topGenres = listOf(genre("Хип-хоп", h + h / 2), genre("Рок", h / 2)),
        ))
        card("off", StatsReport(period, totalPlayedMs = 40 * h, topMoods = moods))
        shot("pc-prompt", 1600, 1000) { GenrePrompt({}, {}) }
        container.close()
    }
}
