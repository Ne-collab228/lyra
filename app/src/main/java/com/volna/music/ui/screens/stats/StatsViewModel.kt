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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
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
import com.volna.music.domain.GenreConsent
import com.volna.music.domain.SettingsRepository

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

/**
 * Текущая дата; эмитит новое значение при смене суток. Проверка раз в минуту (не один длинный delay до полуночи:
 * сон устройства сдвигает таймеры, а проверка даты устойчива к этому).
 */
internal fun currentDateFlow(today: () -> LocalDate = { LocalDate.now() }, checkEveryMs: Long = 60_000L): Flow<LocalDate> = flow {
    var last = today()
    emit(last)
    while (true) {
        delay(checkEveryMs)
        val d = today()
        if (d != last) { last = d; emit(d) }
    }
}

@HiltViewModel
class StatsViewModel @Inject constructor(private val repo: StatsRepository, private val settings: SettingsRepository) : ViewModel() {
    private val zone = ZoneId.systemDefault()
    private val period = MutableStateFlow(StatsPeriod.current(PeriodKind.MONTH))
    private val today = currentDateFlow({ LocalDate.now(zone) })

    init {
        // Наступил новый день/месяц: период, который был «текущим», переезжает на новый текущий.
        viewModelScope.launch {
            var prev: LocalDate? = null
            today.collect { t ->
                val old = prev
                if (old != null) period.update { if (it.isCurrent(old)) StatsPeriod.current(it.kind, t) else it }
                prev = t
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    val ui: StateFlow<StatsUi> = today.flatMapLatest { t ->
        period.flatMapLatest { p ->
            combine(repo.report(p, zone, { t }), repo.hasData, repo.earliest) { report, has, first ->
                StatsUi(p, report, has, first?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }, t)
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StatsUi(period.value, null))

    fun selectKind(kind: PeriodKind) {
        if (period.value.kind != kind) period.value = StatsPeriod.current(kind)
    }

    fun step(by: Int) { period.update { it.shifted(by) } }

    fun pick(p: StatsPeriod) { period.value = p }

    fun enableGenres() {
        viewModelScope.launch { runCatching { settings.update { it.copy(genreConsent = GenreConsent.YES) } } }
    }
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
    @OptIn(ExperimentalCoroutinesApi::class)
    val ui: StateFlow<MonthCardUi?> = currentDateFlow().flatMapLatest { t ->
        // Месяц пересчитывается при смене даты (раньше фиксировался при создании ViewModel).
        repo.report(StatsPeriod.current(PeriodKind.MONTH, t), today = { t })
    }.map { r ->
        val a = r.artistOfPeriod
        MonthCardUi(com.volna.music.data.stats.monthName(r.period.anchor.monthValue), r.totalPlayedMs, r.plays, a?.name, a?.coverUrl)
    }.distinctUntilChanged().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
}
