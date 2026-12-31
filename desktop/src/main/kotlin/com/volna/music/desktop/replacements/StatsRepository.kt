// ДЕСКТОПНАЯ ЗАМЕНА app/.../data/stats/StatsRepository.kt: без Context (папка экспорта задаётся явно). Логика та же.
package com.volna.music.data.stats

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

/** Чтение статистики для экранов, экспорт и сброс. Данные только на этом компьютере. */
class StatsRepository(
    private val dao: StatsDao,
    private val recorder: StatsRecorder,
    private val exportDir: File,
    private val genres: GenreService,
) {
    init { cleanExports() }

    fun report(period: StatsPeriod, zone: ZoneId = ZoneId.systemDefault(), today: () -> LocalDate = { LocalDate.now(zone) }): Flow<StatsReport> =
        combine(
            dao.observeListens(period.fromMs(zone), period.toMs(zone)),
            dao.observeWaveEvents(period.fromMs(zone), period.toMs(zone)),
            genres.lookup,
        ) { l, e, g -> StatsAggregator.aggregate(period, l.map { it.toRecord() }, e.map { it.toRecord() }, zone, today(), genres = g) }
            .flowOn(Dispatchers.Default)

    val earliest: Flow<Long?> = dao.observeEarliest().distinctUntilChanged()

    val hasData: Flow<Boolean> = dao.observeCount().map { it > 0 }.distinctUntilChanged()

    suspend fun reset() {
        recorder.reset()
        // в кэше жанров — имена слушанных артистов
        genres.forget()
    }

    suspend fun export(format: StatsExportFormat): File = withContext(Dispatchers.IO) {
        recorder.flush()
        val listens = dao.allListens().map { it.toRecord() }
        val text = when (format) {
            StatsExportFormat.CSV -> StatsExport.csv(listens)
            StatsExportFormat.JSON -> StatsExport.json(listens, dao.allWaveEvents().map { it.toRecord() })
        }
        exportDir.mkdirs()
        cleanExports()
        File(exportDir, "lyra-stats.${format.extension}").apply { writeText(text, Charsets.UTF_8) }
    }

    fun cleanExports() {
        runCatching { exportDir.listFiles()?.forEach { it.delete() } }
    }
}
