package com.volna.music.ui.screens.diagnostics

import com.volna.music.domain.StreamAttempt

data class DiagTrack(val videoId: String, val title: String)

data class ChunkResult(val ok: Boolean, val detail: String, val bytes: Long = 0, val timeMs: Long = 0)

/** [firstSoundMs] — от prepare() до первой позиции воспроизведения > 0. */
data class PlaybackResult(val ok: Boolean, val detail: String, val firstSoundMs: Long? = null)

/** Результат проверки одного трека. */
data class TrackReport(
    val track: DiagTrack,
    val attempts: List<StreamAttempt>,
    /** Клиент, которым цепочка реально получила поток (resolve), или null. */
    val resolvedClient: String? = null,
    val resolvedItag: Int? = null,
    val resolveError: String? = null,
    /** Альтернативный videoId, по которому играем вместо заблокированного оригинала. */
    val altVideoId: String? = null,
    /** Время резолва цепочки (мс). */
    val resolveMs: Long? = null,
    val chunks: ChunkResult? = null,
    val playback: PlaybackResult? = null,
)

data class ReportEnv(
    val device: String,
    val android: String,
    val appVersion: String,
    val loggedIn: Boolean,
    val dateText: String,
)

object DiagnosticsReport {
    /** Символ ячейки таблицы: ✓ работает, ~ URL есть, но Range 403, ✗ ошибка, - не запускалось. */
    fun cell(a: StreamAttempt?): String = when {
        a == null -> "-"
        a.ok && a.rangeCheckOk != false -> "✓"
        a.error != null && a.rangeCheckOk == false -> "~"
        else -> "✗"
    }

    fun clients(reports: List<TrackReport>): List<String> =
        reports.flatMap { r -> r.attempts.map { it.client } }.distinct()

    /** Сколько треков проработал каждый клиент (полный успех: ok + Range). */
    fun successCounts(reports: List<TrackReport>): Map<String, Int> =
        clients(reports).associateWith { c -> reports.count { r -> r.attempts.firstOrNull { it.client == c }?.let { cell(it) == "✓" } == true } }

    fun summary(reports: List<TrackReport>): String {
        if (reports.isEmpty()) return "рабочий клиент: —"
        val counts = successCounts(reports).filterValues { it > 0 }
        if (counts.isEmpty()) return "рабочий клиент: НЕ НАЙДЕН (0 из ${reports.size} треков)"
        val list = counts.entries.sortedByDescending { it.value }.joinToString(", ") { "${it.key} (${it.value}/${reports.size})" }
        return "рабочий клиент: $list"
    }

    fun table(reports: List<TrackReport>): String {
        val cl = clients(reports)
        if (cl.isEmpty()) return ""
        val w = (cl.maxOf { it.length }).coerceAtLeast(6)
        return buildString {
            append("клиент".padEnd(w)).append(" | ")
            appendLine(reports.indices.joinToString(" ") { (it + 1).toString().padStart(2) })
            for (c in cl) {
                append(c.padEnd(w)).append(" | ")
                appendLine(reports.joinToString(" ") { r -> cell(r.attempts.firstOrNull { it.client == c }).padStart(2) })
            }
        }.trimEnd()
    }

    fun attemptLine(a: StreamAttempt): String {
        val st = if (a.ok) "OK" else "ОШИБКА"
        val range = when (a.rangeCheckOk) { true -> "range=OK"; false -> "range=FAIL"; null -> "range=—" }
        val itags = if (a.itags.isEmpty()) "" else " itags=${a.itags.joinToString(",")}"
        val err = a.error?.let { " — $it" } ?: ""
        return "  ${a.client}: $st$itags $range ${a.timeMs}мс$err"
    }

    /** [wave] — текст карточки «Волна» (последние треки и откуда они), пусто — волну не запускали. */
    fun build(env: ReportEnv, reports: List<TrackReport>, wave: String = ""): String = buildString {
        appendLine("Lyra · проверка воспроизведения")
        appendLine("Дата: ${env.dateText}")
        appendLine("Устройство: ${env.device}")
        appendLine("Android: ${env.android}")
        appendLine("Приложение: ${env.appVersion}")
        appendLine("Вход в аккаунт: ${if (env.loggedIn) "да" else "нет"}")
        if (reports.isNotEmpty()) appendLine("Итог: ${summary(reports)}")
        if (wave.isNotEmpty()) { appendLine(); appendLine(wave) }
        if (reports.isEmpty()) return@buildString
        appendLine()
        appendLine("Таблица (✓ работает, ~ URL есть но Range отклонён, ✗ ошибка):")
        appendLine(table(reports))
        for ((i, r) in reports.withIndex()) {
            appendLine()
            appendLine("== ${i + 1}. ${r.track.title} (${r.track.videoId})")
            r.attempts.forEach { appendLine(attemptLine(it)) }
            appendLine(
                if (r.resolvedClient != null) "  Цепочка: ${r.resolvedClient}, itag=${r.resolvedItag}${r.resolveMs?.let { ", резолв $it мс" } ?: ""}"
                else "  Цепочка: не удалось${r.resolveError?.let { " — $it" } ?: ""}",
            )
            r.altVideoId?.let { appendLine("  Заблокирован, играет альтернатива: $it") }
            r.chunks?.let { appendLine("  Загрузка 2 чанков: ${if (it.ok) "OK" else "ОШИБКА"} ${it.detail}") }
            r.playback?.let { appendLine("  Воспроизведение 5 с: ${if (it.ok) "OK" else "ОШИБКА"} ${it.detail}${it.firstSoundMs?.let { t -> ", до первого звука $t мс" } ?: ""}") }
        }
    }

    private val ID = Regex("^[A-Za-z0-9_-]{11}$")
    private val FROM_URL = listOf(
        Regex("[?&]v=([A-Za-z0-9_-]{11})"),
        Regex("youtu\\.be/([A-Za-z0-9_-]{11})"),
        Regex("/(?:shorts|embed|live)/([A-Za-z0-9_-]{11})"),
    )

    /** Из ссылки YouTube/YouTube Music или голого ID достаёт videoId. null — не похоже. */
    fun parseVideoId(input: String): String? {
        val s = input.trim()
        if (s.isEmpty()) return null
        if (ID.matches(s)) return s
        for (re in FROM_URL) re.find(s)?.let { return it.groupValues[1] }
        return null
    }
}
