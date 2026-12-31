package com.volna.music.data.stats

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/** Чтение статистики для экранов, экспорт и сброс. Данные только на устройстве. */
@Singleton
class StatsRepository @Inject constructor(
    private val dao: StatsDao,
    private val recorder: StatsRecorder,
    @ApplicationContext private val context: Context,
    private val genres: GenreService,
) {
    init { cleanExports() }

    /** Отчёт за период; пересчитывается при каждой новой записи. */
    fun report(period: StatsPeriod, zone: ZoneId = ZoneId.systemDefault(), today: () -> LocalDate = { LocalDate.now(zone) }): Flow<StatsReport> =
        combine(
            dao.observeListens(period.fromMs(zone), period.toMs(zone)),
            dao.observeWaveEvents(period.fromMs(zone), period.toMs(zone)),
            genres.lookup,
        ) { l, e, g -> StatsAggregator.aggregate(period, l.map { it.toRecord() }, e.map { it.toRecord() }, zone, today(), genres = g) }
            .flowOn(Dispatchers.Default)

    /** Время первого прослушивания (для выбора месяца/года); null — данных нет. */
    val earliest: Flow<Long?> = dao.observeEarliest().distinctUntilChanged()

    val hasData: Flow<Boolean> = dao.observeCount().map { it > 0 }.distinctUntilChanged()

    suspend fun reset() {
        recorder.reset()
        // в кэше жанров — имена слушанных артистов
        genres.forget()
    }

    /** Пишет выгрузку во временный файл (cache/exports) и возвращает его. */
    suspend fun export(format: StatsExportFormat): File = withContext(Dispatchers.IO) {
        recorder.flush()
        val listens = dao.allListens().map { it.toRecord() }
        val text = when (format) {
            StatsExportFormat.CSV -> StatsExport.csv(listens)
            StatsExportFormat.JSON -> StatsExport.json(listens, dao.allWaveEvents().map { it.toRecord() })
        }
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        cleanExports()
        File(dir, "lyra-stats.${format.extension}").apply { writeText(text, Charsets.UTF_8) }
    }

    /** Старые выгрузки (в них вся история прослушиваний) не должны копиться в cache/exports. */
    fun cleanExports() {
        runCatching { File(context.cacheDir, "exports").listFiles()?.forEach { it.delete() } }
    }
}
