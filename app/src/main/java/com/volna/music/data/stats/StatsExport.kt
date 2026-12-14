package com.volna.music.data.stats

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant

enum class StatsExportFormat(val extension: String, val mime: String) {
    CSV("csv", "text/csv"), JSON("json", "application/json"),
}

/** Выгрузка всей статистики: каждое прослушивание отдельной строкой. */
object StatsExport {
    private val header = listOf(
        "started_at", "video_id", "title", "artists", "album", "duration_s", "played_s", "source", "offline", "outcome", "counted", "tags",
    )

    fun csv(listens: List<ListenRecord>): String = buildString {
        append(header.joinToString(",")).append('\n')
        for (l in listens) {
            val row = listOf(
                Instant.ofEpochMilli(l.startedAt).toString(), l.videoId, l.title, l.artistsText, l.albumTitle.orEmpty(),
                (l.durationMs / 1000).toString(), (l.playedMs / 1000).toString(), l.source.name, l.offline.toString(),
                l.outcome.name, l.counted.toString(), l.tags.joinToString(" "),
            )
            append(row.joinToString(",") { csvCell(it) }).append('\n')
        }
    }

    internal fun csvCell(v: String): String {
        // защита от «формул» в Excel/Sheets: ячейка, начинающаяся с = + - @ (а также табуляции/CR), получает апостроф
        val safe = if (v.isNotEmpty() && v[0] in "=+-@\t\r") "'$v" else v
        return if (safe.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + safe.replace("\"", "\"\"") + "\"" else safe
    }

    fun json(listens: List<ListenRecord>, events: List<WaveEventRecord>, exportedAt: Long = System.currentTimeMillis()): String {
        val root = buildJsonObject {
            put("app", "Lyra")
            put("version", 1)
            put("exportedAt", Instant.ofEpochMilli(exportedAt).toString())
            put("listens", JsonArray(listens.map { l ->
                buildJsonObject {
                    put("startedAt", Instant.ofEpochMilli(l.startedAt).toString())
                    put("videoId", l.videoId)
                    put("title", l.title)
                    put("artists", JsonArray(l.artists.map { a -> buildJsonObject { put("id", a.id?.let { JsonPrimitive(it) } ?: JsonNull); put("name", a.name) } }))
                    put("album", l.albumTitle?.let { JsonPrimitive(it) } ?: JsonNull)
                    put("durationMs", l.durationMs)
                    put("playedMs", l.playedMs)
                    put("source", l.source.name)
                    put("offline", l.offline)
                    put("outcome", l.outcome.name)
                    put("counted", l.counted)
                    put("tags", JsonArray(l.tags.map { JsonPrimitive(it) }))
                }
            }))
            put("waveEvents", JsonArray(events.map { e ->
                buildJsonObject {
                    put("at", Instant.ofEpochMilli(e.at).toString())
                    put("type", e.type.name)
                    put("videoId", e.videoId)
                    put("artistKey", e.artistKey?.let { JsonPrimitive(it) } ?: JsonNull)
                }
            }))
        }
        return Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), root)
    }
}
