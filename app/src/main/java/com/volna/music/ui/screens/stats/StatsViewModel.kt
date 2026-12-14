package com.volna.music.ui.screens.stats

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.volna.music.data.stats.PeriodKind
import com.volna.music.data.stats.StatsExportFormat
import com.volna.music.data.stats.StatsPeriod
import com.volna.music.data.stats.StatsReport
import com.volna.music.data.stats.StatsRepository
import com.volna.music.ui.navigation.UiCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject

@Immutable
data class StatsUi(
    val period: StatsPeriod,
    /** null — ещё считается. */
    val report: StatsReport? = null,
    /** Есть ли хоть одно прослушивание за всё время. */
    val hasAnyData: Boolean = true,
    /** Дата первого прослушивания (ограничивает «назад» и выбор месяца/года). */
    val firstDate: LocalDate? = null,
    val today: LocalDate = LocalDate.now(),
) {
    val canStepForward: Boolean get() = period.kind != PeriodKind.ALL && !period.isCurrent(today)
    val canStepBack: Boolean
        get() {
            if (period.kind == PeriodKind.ALL) return false
            val first = firstDate ?: return false
            return (period.startDate() ?: return false) > StatsPeriod.current(period.kind, first).startDate()!!
        }

    /** Периоды, доступные для выбора (от нового к старому): месяцы и годы с данными; для недели и «всего» выбора нет. */
    val pickerOptions: List<StatsPeriod>
        get() {
            val first = firstDate ?: return emptyList()
            if (period.kind != PeriodKind.MONTH && period.kind != PeriodKind.YEAR) return emptyList()
            val out = ArrayList<StatsPeriod>()
            var p = StatsPeriod.current(period.kind, today)
            val stop = StatsPeriod.current(period.kind, first).startDate()!!
            while (p.startDate()!! >= stop && out.size < 240) { out += p; p = p.shifted(-1) }
            return out
        }
}

@HiltViewModel
class StatsViewModel @Inject constructor(private val repo: StatsRepository) : ViewModel() {
    private val zone = ZoneId.systemDefault()
    private val period = MutableStateFlow(StatsPeriod.current(PeriodKind.MONTH))

    @OptIn(ExperimentalCoroutinesApi::class)
    val ui: StateFlow<StatsUi> = period.flatMapLatest { p ->
        combine(repo.report(p, zone), repo.hasData, repo.earliest) { report, has, first ->
            StatsUi(p, report, has, first?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }, LocalDate.now(zone))
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StatsUi(period.value, null))

    fun selectKind(kind: PeriodKind) {
        if (period.value.kind != kind) period.value = StatsPeriod.current(kind)
    }

    fun step(by: Int) { period.update { it.shifted(by) } }

    fun pick(p: StatsPeriod) { period.value = p }
}

/** Настройки статистики: экспорт и сброс. */
@HiltViewModel
class StatsSettingsViewModel @Inject constructor(
    private val repo: StatsRepository,
    private val coordinator: UiCoordinator,
) : ViewModel() {
    fun reset() {
        viewModelScope.launch {
            runCatching { repo.reset() }
                .onSuccess { coordinator.message("Статистика сброшена") }
                .onFailure { coordinator.message("Не удалось сбросить статистику") }
        }
    }

    /** Готовит файл и отдаёт его на «Поделиться». */
    fun export(format: StatsExportFormat, share: (File, String) -> Unit) {
        viewModelScope.launch {
            runCatching { repo.export(format) }
                .onSuccess { share(it, format.mime) }
                .onFailure { coordinator.message("Не удалось подготовить экспорт") }
        }
    }
}

@Immutable
data class MonthCardUi(
    val monthTitle: String,
    val totalPlayedMs: Long,
    val plays: Int,
    val artistName: String?,
    val artistCoverUrl: String?,
) {
    val hasData: Boolean get() = totalPlayedMs > 0 || plays > 0
}

/** Данные для карточки «Ваш месяц» на главной. */
@HiltViewModel
class MonthStatsViewModel @Inject constructor(repo: StatsRepository) : ViewModel() {
    val ui: StateFlow<MonthCardUi?> = repo.report(StatsPeriod.current(PeriodKind.MONTH)).map { r ->
        val a = r.artistOfPeriod
        MonthCardUi(com.volna.music.data.stats.monthName(r.period.anchor.monthValue), r.totalPlayedMs, r.plays, a?.name, a?.coverUrl)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
}
