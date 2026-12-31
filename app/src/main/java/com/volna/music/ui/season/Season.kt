package com.volna.music.ui.season

import com.volna.music.domain.AppSettings
import com.volna.music.domain.GenreConsent
import java.time.LocalDate

/** Часы сезонных вещей. Подменяются только в тестах. */
object SeasonClock {
    var today: () -> LocalDate = { LocalDate.now() }
}

/** Вопрос о новогоднем оформлении задаётся с 1 декабря по 14 января. */
fun newYearPromptSeason(d: LocalDate): Boolean = d.monthValue == 12 || (d.monthValue == 1 && d.dayOfMonth <= 14)

/** Переключатель в настройках виден с 1 декабря по 31 января или пока оформление включено. */
fun newYearSwitchVisible(s: AppSettings, today: LocalDate): Boolean = s.newYear || today.monthValue == 12 || today.monthValue == 1

/**
 * После 31 января оформление один раз выключается само; null — менять нечего. Запоминается год декабря прошедшей зимы:
 * включённое потом вручную остаётся включённым до следующей весны. Заведомо неверные часы (раньше 2026 года) ничего
 * не выключают.
 */
fun newYearAutoOff(s: AppSettings, today: LocalDate): AppSettings? {
    if (today.year < 2026 || today.monthValue == 12 || today.monthValue == 1) return null
    val season = today.year - 1
    return if (s.newYearOffSeason == season) null else s.copy(newYear = false, newYearOffSeason = season)
}

/**
 * Вопросы при входе в порядке показа: по одному, следующий — после ответа на предыдущий. Новый вопрос добавляется
 * строкой здесь и веткой в [LaunchPrompts]; ответ обязан менять настройки так, чтобы [pending] стал false.
 */
enum class LaunchPrompt {
    NewYear {
        override fun pending(s: AppSettings, today: LocalDate) = !s.newYearAsked && newYearPromptSeason(today)
    },

    /** Жанры артистов из Apple: без ответа спрашиваем не больше [GENRE_MAX_ASKS] раз, потом считаем, что «нет». */
    Genres {
        override fun pending(s: AppSettings, today: LocalDate) = s.genreConsent == GenreConsent.NOT_ASKED && s.genreAsks < GENRE_MAX_ASKS
    };

    abstract fun pending(s: AppSettings, today: LocalDate): Boolean
}

/**
 * Какой вопрос задать сейчас. Сначала знакомство и выбор артистов; [deferred] — приложение открыто по ссылке или из
 * уведомления, вопросы ждут обычного запуска.
 */
fun nextLaunchPrompt(s: AppSettings, today: LocalDate, deferred: Boolean = false): LaunchPrompt? =
    if (!s.tourDone || !s.onboardingDone || deferred) null else LaunchPrompt.entries.firstOrNull { it.pending(s, today) }

/** Ответ на новогодний вопрос; закрытие вопроса — это «не сейчас». */
fun answerNewYear(s: AppSettings, enable: Boolean): AppSettings = s.copy(newYearAsked = true, newYear = s.newYear || enable)

const val GENRE_MAX_ASKS = 2

fun answerGenres(s: AppSettings, enable: Boolean): AppSettings = s.copy(genreConsent = if (enable) GenreConsent.YES else GenreConsent.NO)
