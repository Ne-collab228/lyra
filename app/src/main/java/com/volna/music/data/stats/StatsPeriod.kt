package com.volna.music.data.stats

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

enum class PeriodKind { WEEK, MONTH, YEAR, ALL }

/** Одна колонка графика. */
data class BucketRange(val label: String, val startMs: Long, val endMs: Long, val title: String = label)

/**
 * Период статистики: неделя (пн–вс), календарный месяц, год или всё время. [anchor] — любая дата внутри периода,
 * [shift] сдвигает на N периодов (−1 — предыдущий). Для [PeriodKind.ALL] якорь и сдвиг не важны.
 */
data class StatsPeriod(val kind: PeriodKind, val anchor: LocalDate) {

    fun shifted(by: Int): StatsPeriod = when (kind) {
        PeriodKind.WEEK -> copy(anchor = anchor.plusWeeks(by.toLong()))
        PeriodKind.MONTH -> copy(anchor = anchor.plusMonths(by.toLong()))
        PeriodKind.YEAR -> copy(anchor = anchor.plusYears(by.toLong()))
        PeriodKind.ALL -> this
    }

    /** Первый день периода (для [PeriodKind.ALL] — null: определяется данными). */
    fun startDate(): LocalDate? = when (kind) {
        PeriodKind.WEEK -> anchor.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        PeriodKind.MONTH -> anchor.withDayOfMonth(1)
        PeriodKind.YEAR -> anchor.withDayOfYear(1)
        PeriodKind.ALL -> null
    }

    /** День после последнего дня периода (null для «всё время»). */
    fun endDateExclusive(): LocalDate? = when (kind) {
        PeriodKind.WEEK -> startDate()!!.plusWeeks(1)
        PeriodKind.MONTH -> startDate()!!.plusMonths(1)
        PeriodKind.YEAR -> startDate()!!.plusYears(1)
        PeriodKind.ALL -> null
    }

    fun fromMs(zone: ZoneId): Long = startDate()?.atStartOfDay(zone)?.toInstant()?.toEpochMilli() ?: 0L

    fun toMs(zone: ZoneId): Long = endDateExclusive()?.atStartOfDay(zone)?.toInstant()?.toEpochMilli() ?: Long.MAX_VALUE

    /** Заголовок периода: «Эта неделя / 8–14 дек.», «Декабрь 2026», «2026», «Всё время». */
    fun title(today: LocalDate = LocalDate.now()): String = when (kind) {
        PeriodKind.WEEK -> {
            val s = startDate()!!
            val e = s.plusDays(6)
            if (s == today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))) "Эта неделя"
            else if (s.month == e.month) "${s.dayOfMonth}–${e.dayOfMonth} ${monthShort(e.monthValue)}"
            else "${s.dayOfMonth} ${monthShort(s.monthValue)} – ${e.dayOfMonth} ${monthShort(e.monthValue)}"
        }
        PeriodKind.MONTH -> "${monthName(anchor.monthValue)} ${anchor.year}"
        PeriodKind.YEAR -> "${anchor.year}"
        PeriodKind.ALL -> "Всё время"
    }

    /** Заголовок в предложном падеже для подписи «за …». */
    fun isCurrent(today: LocalDate): Boolean = when (kind) {
        PeriodKind.ALL -> true
        else -> this == current(kind, today)
    }

    companion object {
        fun current(kind: PeriodKind, today: LocalDate = LocalDate.now()): StatsPeriod =
            StatsPeriod(kind, when (kind) {
                PeriodKind.WEEK -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                PeriodKind.MONTH -> today.withDayOfMonth(1)
                PeriodKind.YEAR -> today.withDayOfYear(1)
                PeriodKind.ALL -> today
            })
    }
}

private val MonthNames = listOf("Январь", "Февраль", "Март", "Апрель", "Май", "Июнь", "Июль", "Август", "Сентябрь", "Октябрь", "Ноябрь", "Декабрь")
private val MonthShort = listOf("янв.", "февр.", "март", "апр.", "мая", "июня", "июля", "авг.", "сент.", "окт.", "нояб.", "дек.")
private val WeekdayShort = listOf("пн", "вт", "ср", "чт", "пт", "сб", "вс")

fun monthName(month: Int) = MonthNames[month - 1]
fun monthShort(month: Int) = MonthShort[month - 1]
fun weekdayShort(dow: DayOfWeek) = WeekdayShort[dow.value - 1]

private fun dayTitle(d: LocalDate) = "${weekdayShort(d.dayOfWeek)}, ${d.dayOfMonth} ${monthShort(d.monthValue)}"

/**
 * Колонки графика: неделя — 7 дней, месяц — дни, год — 12 месяцев, «всё время» — месяцы
 * (если период длиннее 18 месяцев — годы).
 */
fun bucketsFor(period: StatsPeriod, zone: ZoneId, firstListenMs: Long?, today: LocalDate): List<BucketRange> {
    fun ms(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()
    return when (period.kind) {
        PeriodKind.WEEK -> {
            val s = period.startDate()!!
            (0 until 7).map { i -> val d = s.plusDays(i.toLong()); BucketRange(weekdayShort(d.dayOfWeek), ms(d), ms(d.plusDays(1)), dayTitle(d)) }
        }
        PeriodKind.MONTH -> {
            val s = period.startDate()!!
            val len = YearMonth.from(s).lengthOfMonth()
            (0 until len).map { i -> val d = s.plusDays(i.toLong()); BucketRange("${d.dayOfMonth}", ms(d), ms(d.plusDays(1)), dayTitle(d)) }
        }
        PeriodKind.YEAR -> {
            val s = period.startDate()!!
            (0 until 12).map { i -> val d = s.plusMonths(i.toLong()); BucketRange(monthShort(d.monthValue).take(3).trimEnd('.'), ms(d), ms(d.plusMonths(1)), "${monthName(d.monthValue)} ${d.year}") }
        }
        PeriodKind.ALL -> {
            val first = firstListenMs?.let { java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalDate() } ?: today
            val firstMonth = first.withDayOfMonth(1)
            val lastMonth = today.withDayOfMonth(1)
            val months = java.time.temporal.ChronoUnit.MONTHS.between(firstMonth, lastMonth).toInt() + 1
            if (months <= 18) {
                (0 until months).map { i -> val d = firstMonth.plusMonths(i.toLong()); BucketRange(monthShort(d.monthValue).take(3).trimEnd('.'), ms(d), ms(d.plusMonths(1)), "${monthName(d.monthValue)} ${d.year}") }
            } else {
                val fy = first.year
                (fy..today.year).map { y -> BucketRange("$y", ms(LocalDate.of(y, 1, 1)), ms(LocalDate.of(y + 1, 1, 1))) }
            }
        }
    }
}
