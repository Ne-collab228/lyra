package com.volna.music.ui

import com.volna.music.domain.AppSettings
import com.volna.music.domain.GenreConsent
import com.volna.music.domain.ThemeMode
import com.volna.music.ui.season.LaunchPrompt
import com.volna.music.ui.season.answerNewYear
import com.volna.music.ui.season.newYearAutoOff
import com.volna.music.ui.season.newYearPromptSeason
import com.volna.music.ui.season.newYearSwitchVisible
import com.volna.music.ui.season.nextLaunchPrompt
import com.volna.music.ui.season.snowRuns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class NewYearTest {
    private val nov30 = LocalDate.of(2026, 11, 30)
    private val dec1 = LocalDate.of(2026, 12, 1)
    private val dec31 = LocalDate.of(2026, 12, 31)
    private val jan1 = LocalDate.of(2027, 1, 1)
    private val jan14 = LocalDate.of(2027, 1, 14)
    private val jan15 = LocalDate.of(2027, 1, 15)
    private val jan31 = LocalDate.of(2027, 1, 31)
    private val feb1 = LocalDate.of(2027, 2, 1)

    private val fresh = AppSettings()
    private val updated = AppSettings(onboardingDone = true, tourDone = true, genreConsent = GenreConsent.NO)

    @Test fun dates() {
        val prompt = listOf(nov30, dec1, dec31, jan1, jan14, jan15, jan31, feb1).map(::newYearPromptSeason)
        assertEquals(listOf(false, true, true, true, true, false, false, false), prompt)
        val switch = listOf(nov30, dec1, dec31, jan1, jan14, jan15, jan31, feb1).map { newYearSwitchVisible(updated, it) }
        assertEquals(listOf(false, true, true, true, true, true, true, false), switch)
        assertTrue("включённое всегда можно выключить", newYearSwitchVisible(updated.copy(newYear = true), nov30))
    }

    @Test fun askedOnceForNewAndUpdated() {
        // новому: после знакомства и выбора артистов
        assertNull(nextLaunchPrompt(fresh, dec31))
        assertNull(nextLaunchPrompt(fresh.copy(tourDone = true), dec31))
        assertEquals(LaunchPrompt.NewYear, nextLaunchPrompt(fresh.copy(tourDone = true, onboardingDone = true), dec31))
        // обновившемуся: при запуске; по ссылке и из уведомления — не сейчас
        assertNull(nextLaunchPrompt(updated.copy(tourDone = false), dec31))
        assertEquals(LaunchPrompt.NewYear, nextLaunchPrompt(updated, dec31))
        assertNull(nextLaunchPrompt(updated, dec31, deferred = true))
        assertNull(nextLaunchPrompt(updated, jan15))
        for (answer in listOf(true, false)) {
            val after = answerNewYear(updated, answer)
            assertEquals(answer, after.newYear)
            assertNull(nextLaunchPrompt(after, dec31))
            assertNull(nextLaunchPrompt(after, LocalDate.of(2027, 12, 5)))
        }
    }

    @Test fun promptsGoOneByOne() {
        var s = updated.copy(genreConsent = GenreConsent.NOT_ASKED)
        val asked = mutableListOf<LaunchPrompt>()
        while (true) {
            val next = nextLaunchPrompt(s, dec31) ?: break
            assertFalse("вопрос повторился: ответ не меняет настройки", next in asked)
            asked += next
            s = when (next) {
                LaunchPrompt.NewYear -> answerNewYear(s, false)
                LaunchPrompt.Genres -> com.volna.music.ui.season.answerGenres(s, false)
            }
        }
        assertEquals(LaunchPrompt.entries.toList(), asked)
    }

    @Test fun themeSurvivesSwitchingOff() {
        for (theme in ThemeMode.entries) {
            val before = updated.copy(theme = theme)
            val on = answerNewYear(before, true)
            assertEquals(theme, on.theme)
            assertEquals(before, on.copy(newYear = false, newYearAsked = false))
        }
    }

    private fun day(s: AppSettings, d: LocalDate) = newYearAutoOff(s, d) ?: s

    @Test fun turnsOffOnceAfterJanuary() {
        var s = updated.copy(newYear = true)
        for (d in listOf(dec31, jan1, jan15, jan31)) s = day(s, d)
        assertTrue("через Новый год не выключается", s.newYear)
        s = day(s, feb1)
        assertFalse(s.newYear)
        // включённое вручную остаётся
        s = day(s.copy(newYear = true), LocalDate.of(2027, 2, 2))
        s = day(s, LocalDate.of(2027, 11, 30))
        s = day(s, LocalDate.of(2027, 12, 31))
        assertTrue(s.newYear)
        // а следующей весной снова выключается
        assertFalse(day(s, LocalDate.of(2028, 2, 1)).newYear)
    }

    @Test fun wrongClock() {
        val on = updated.copy(newYear = true)
        assertNull("сброшенные часы ничего не выключают", newYearAutoOff(on, LocalDate.of(1970, 6, 1)))
        // часы убежали вперёд и вернулись: следующей весной всё равно выключится
        var s = day(on, LocalDate.of(2031, 3, 1))
        assertFalse(s.newYear)
        s = day(s.copy(newYear = true), dec31)
        assertTrue(s.newYear)
        assertFalse(day(s, feb1).newYear)
    }

    @Test fun snowStops() {
        assertTrue(snowRuns(motion = true, visible = true, lowPower = false, powerSave = false))
        assertFalse(snowRuns(motion = false, visible = true, lowPower = false, powerSave = false))
        assertFalse(snowRuns(motion = true, visible = false, lowPower = false, powerSave = false))
        assertFalse(snowRuns(motion = true, visible = true, lowPower = true, powerSave = false))
        assertFalse(snowRuns(motion = true, visible = true, lowPower = false, powerSave = true))
        assertFalse(snowRuns(motion = true, visible = true, lowPower = false, powerSave = false, clip = true))
    }
}
