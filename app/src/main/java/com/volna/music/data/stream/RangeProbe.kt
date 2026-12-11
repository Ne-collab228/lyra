package com.volna.music.data.stream

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

data class RangeCheck(val ok: Boolean, val detail: String)

fun interface RangeChecker {
    suspend fun check(url: String, headers: Map<String, String>, contentLength: Long?, second: Boolean): RangeCheck
}

/** Проверка прямого URL реальными Range-запросами (начало и середина файла). */
class RangeProbe(private val http: OkHttpClient) : RangeChecker {

    /** Один Range [start, start+len). Успех — 200/206 и хотя бы один байт тела. */
    suspend fun fetchRange(url: String, headers: Map<String, String>, start: Long, len: Long): Pair<Int, Long> =
        withContext(Dispatchers.IO) {
            val rb = Request.Builder().url(url).header("Range", "bytes=$start-${start + len - 1}")
            for ((k, v) in headers) rb.header(k, v)
            try {
                http.newCall(rb.build()).execute().use { r ->
                    if (r.code != 200 && r.code != 206) return@use r.code to 0L
                    val src = r.body.source()
                    src.request(len)
                    r.code to minOf(src.buffer.size, len)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                0 to 0L
            }
        }

    /**
     * Два диапазона: начало файла и середина (или 256 КБ, если размер неизвестен).
     * [second] = false — только первый (быстрая проверка при воспроизведении).
     */
    override suspend fun check(url: String, headers: Map<String, String>, contentLength: Long?, second: Boolean): RangeCheck {
        val len = 1024L
        val (c1, n1) = fetchRange(url, headers, 0, len)
        if (n1 <= 0) return RangeCheck(false, "Range №1: HTTP $c1")
        if (!second) return RangeCheck(true, "Range №1 OK ($c1)")
        val mid = if (contentLength != null && contentLength > 2 * len) contentLength / 2 else 256 * 1024L
        val (c2, n2) = fetchRange(url, headers, mid, len)
        if (n2 <= 0) return RangeCheck(false, "Range №1 OK ($c1), Range №2 (с $mid): HTTP $c2")
        return RangeCheck(true, "Range №1/№2 OK ($c1/$c2)")
    }
}
