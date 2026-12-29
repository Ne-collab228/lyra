package com.volna.music.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.Density
import com.github.takahirom.roborazzi.captureRoboImage
import com.volna.music.domain.AppSettings
import com.volna.music.domain.ThemeMode
import com.volna.music.ui.screens.onboarding.TOUR_PAGES
import com.volna.music.ui.screens.onboarding.TourScreen
import com.volna.music.ui.screens.onboarding.shouldShowTour
import com.volna.music.ui.theme.VolnaTheme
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xxhdpi")
class TourTest {
    @get:Rule val rule = createComposeRule()

    private var closed = 0
    private val frames = File("build/frames")

    private fun show(theme: ThemeMode = ThemeMode.BLACK, fontScale: Float = 1f, fromSettings: Boolean = false, page: Int = 0) {
        rule.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) {
                VolnaTheme(theme) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        TourScreen(fromSettings, onClose = { closed++ }, initialPage = page)
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun capture(name: String) {
        frames.mkdirs()
        // появление элементов картинки идёт с задержками: дать ему закончиться
        rule.mainClock.advanceTimeBy(3_000)
        rule.waitForIdle()
        rule.onRoot().captureRoboImage(File(frames, "$name.png").path)
    }

    @Test fun orderForNewUpdatedAndDeferred() {
        val new = AppSettings()
        val updated = AppSettings(onboardingDone = true)
        assertTrue(shouldShowTour(new, deferred = false))
        assertTrue(shouldShowTour(updated, deferred = false))
        assertTrue(shouldShowTour(new, deferred = true)) // новому всё равно предстоит выбор артистов
        assertFalse(shouldShowTour(updated, deferred = true))
        assertFalse(shouldShowTour(new.copy(tourDone = true), deferred = false))
        assertFalse(shouldShowTour(updated.copy(tourDone = true), deferred = false))
    }

    @Test fun pagesGoForwardBackAndClose() {
        show()
        rule.onNodeWithContentDescription("Страница 1 из $TOUR_PAGES").assertExists()
        rule.onNodeWithText("Моя волна").assertExists()
        rule.onRoot().performTouchInput { swipeLeft() }
        rule.onNodeWithContentDescription("Страница 2 из $TOUR_PAGES").assertExists()
        rule.onNodeWithText("Назад").performClick()
        rule.onNodeWithContentDescription("Страница 1 из $TOUR_PAGES").assertExists()
        repeat(TOUR_PAGES - 1) { rule.onNodeWithText("Далее").performClick(); rule.waitForIdle() }
        assertEquals(0, closed)
        rule.onNodeWithText("Начать").performClick()
        assertEquals(1, closed)
        rule.onNodeWithText("Пропустить").performClick()
        assertEquals(2, closed)
    }

    @Test @Config(qualifiers = "w360dp-h640dp-xhdpi") fun smallScreenWithBigFontScrolls() {
        show(fontScale = 1.3f, page = 3)
        rule.onNodeWithText("Плеером удобно управлять", substring = true).performScrollTo()
        rule.onNodeWithText("Далее").assertExists()
        capture("tour-phone-small-font13-4")
    }

    private fun page(theme: ThemeMode, name: String, page: Int) {
        show(theme, page = page)
        capture("$name-${page + 1}")
    }

    @Test fun dark1() = page(ThemeMode.BLACK, "tour-phone-dark", 0)
    @Test fun dark2() = page(ThemeMode.BLACK, "tour-phone-dark", 1)
    @Test fun dark3() = page(ThemeMode.BLACK, "tour-phone-dark", 2)
    @Test fun dark4() = page(ThemeMode.BLACK, "tour-phone-dark", 3)
    @Test fun dark5() = page(ThemeMode.BLACK, "tour-phone-dark", 4)
    @Test fun light1() = page(ThemeMode.LIGHT, "tour-phone-light", 0)
    @Test fun light3() = page(ThemeMode.LIGHT, "tour-phone-light", 2)
    @Test fun light4() = page(ThemeMode.LIGHT, "tour-phone-light", 3)
}
