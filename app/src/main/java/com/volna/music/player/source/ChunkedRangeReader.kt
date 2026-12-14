package com.volna.music.player.source

import okhttp3.Call
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream

/**
 * Что нужно знать читателю о потоке: адрес, заголовки, размер и срок жизни.
 * Не хранится долго: URL YouTube живёт ~6 часов и привязан к IP.
 */
data class RangeSource(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    /** Полный размер файла, если известен (StreamInfo.contentLength). */
    val totalLength: Long? = null,
    val chunkSize: Long = DEFAULT_CHUNK_SIZE,
    /** Момент (System.currentTimeMillis), после которого url недействителен; 0 — не проверять. */
    val expiresAtMs: Long = 0L,
) {
    companion object {
        const val DEFAULT_CHUNK_SIZE: Long = 10L * 1024 * 1024
    }
}

/** Блокирующее обновление ссылки: invalidate + новый resolve. Вызывается на 403/410 и перед истечением. */
fun interface RangeSourceRefresher {
    @Throws(IOException::class)
    fun refresh(): RangeSource
}

/** Сервер ответил кодом, который мы не умеем обработать. */
class HttpStatusException(val code: Int, message: String? = null) : IOException(message ?: "HTTP $code")

/**
 * Читает файл по HTTP строго Range-кусками (`Range: bytes=a-b`), а не одним GET —
 * YouTube при одном GET отдаёт со скоростью воспроизведения (docs/research/youtube.md §6.1).
 *
 * Правила:
 *  - 403/410 → [RangeSourceRefresher.refresh] и ОДНА повторная попытка этого куска;
 *  - ссылка близка к истечению → обновление до запроса (не считается ошибкой);
 *  - обрыв посреди куска → переоткрытие с текущей позиции (до [maxIoRetries] раз подряд);
 *  - сервер проигнорировал Range (200) → читаем тело, пропустив начало, и считаем его последним куском.
 * Класс не потокобезопасен; не зависит от Android.
 */
class ChunkedRangeReader(
    private val client: Call.Factory,
    initial: RangeSource,
    private val refresher: RangeSourceRefresher? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxIoRetries: Int = 2,
    private val expiryMarginMs: Long = 30_000L,
    /** Размер Range-запроса по порядковому номеру запроса после [open] (0 — первый, обычно маленький); null — [RangeSource.chunkSize]. */
    private val chunkSizeFor: ((requestIndex: Int) -> Long)? = null,
) {
    private var source: RangeSource = initial
    private var total: Long = initial.totalLength ?: UNKNOWN

    private var response: Response? = null
    private var stream: InputStream? = null
    private var chunkRemaining = 0L
    private var pos = 0L
    private var end = UNKNOWN
    private var opened = false
    private var wholeBodyMode = false

    /** Подтверждённый размер файла (Content-Range/Content-Length/StreamInfo) или null. */
    val knownTotal: Long? get() = total.takeIf { it != UNKNOWN }

    /** Сколько запросов (кусков) сделано — для тестов и диагностики. */
    var requestCount = 0
        private set
    var refreshCount = 0
        private set

    /** Запросов с момента последнего [open] (для политики размера куска). */
    private var requestsSinceOpen = 0
    /** Байт, запрошенных Range-ами всего (верхняя оценка сетевого трафика) — для тестов и диагностики. */
    var requestedBytes = 0L
        private set

    /**
     * Открывает чтение с [position]; [length] < 0 — до конца файла.
     * Возвращает число доступных байт или [UNKNOWN], если размер файла неизвестен.
     * Первый кусок запрашивается сразу, чтобы ошибки всплыли при открытии.
     */
    @Throws(IOException::class)
    fun open(position: Long, length: Long = UNKNOWN): Long {
        require(position >= 0) { "position < 0" }
        close()
        opened = true
        requestsSinceOpen = 0
        pos = position
        end = if (length >= 0) position + length else UNKNOWN
        if (total != UNKNOWN) {
            if (position > total) throw HttpStatusException(416, "Позиция $position за пределами файла ($total)")
            end = if (end == UNKNOWN) total else minOf(end, total)
        }
        if (end != UNKNOWN && pos >= end) return 0L
        fetchChunk()
        // fetchChunk мог узнать размер из Content-Range
        if (total != UNKNOWN) end = if (end == UNKNOWN) total else minOf(end, total)
        return if (end == UNKNOWN) UNKNOWN else end - pos
    }

    /** -1 — конец данных. */
    @Throws(IOException::class)
    fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        check(opened) { "не открыт" }
        if (length == 0) return 0
        var ioFailures = 0
        while (true) {
            if (end != UNKNOWN && pos >= end) return -1
            if (chunkRemaining <= 0L) {
                if (wholeBodyMode) return -1
                fetchChunk()
                if (chunkRemaining <= 0L) return -1
            }
            val want = minOf(length.toLong(), chunkRemaining).toInt()
            val n = try {
                stream!!.read(buffer, offset, want)
            } catch (e: IOException) {
                if (++ioFailures > maxIoRetries) throw e
                reopenAtCurrent()
                continue
            }
            if (n < 0) {
                // Тело закончилось раньше обещанного.
                if (chunkRemaining > 0 && !wholeBodyMode) {
                    if (++ioFailures > maxIoRetries) throw IOException("Обрыв: ожидалось ещё $chunkRemaining байт")
                    reopenAtCurrent()
                    continue
                }
                return -1
            }
            pos += n
            chunkRemaining -= n
            return n
        }
    }

    fun close() {
        runCatching { stream?.close() }
        runCatching { response?.close() }
        stream = null
        response = null
        chunkRemaining = 0
        opened = false
        wholeBodyMode = false
    }

    private fun reopenAtCurrent() {
        runCatching { stream?.close() }
        runCatching { response?.close() }
        stream = null
        response = null
        chunkRemaining = 0
        fetchChunk()
    }

    private fun refreshSource() {
        val r = refresher ?: throw HttpStatusException(403, "Ссылка недействительна, обновить нечем")
        source = r.refresh()
        refreshCount++
        if (source.totalLength != null) total = source.totalLength!!
    }

    private fun fetchChunk() {
        if (source.expiresAtMs > 0 && refresher != null && clock() >= source.expiresAtMs - expiryMarginMs) {
            refreshSource()
        }
        var refreshedForThisChunk = false
        while (true) {
            val chunkEnd = chunkEndFor(pos)
            val request = Request.Builder().url(source.url).apply {
                header("Accept-Encoding", "identity")
                source.headers.forEach { (k, v) -> header(k, v) }
                header("Range", "bytes=$pos-${chunkEnd - 1}")
            }.build()
            requestCount++
            requestsSinceOpen++
            requestedBytes += chunkEnd - pos
            val resp = client.newCall(request).execute()
            when (resp.code) {
                206 -> {
                    val range = parseContentRange(resp.header("Content-Range"))
                    if (range?.total != null) total = range.total
                    val body = resp.body
                    val len = body.contentLength().takeIf { it >= 0 } ?: range?.let { it.last - it.first + 1 } ?: (chunkEnd - pos)
                    response = resp
                    stream = body.byteStream()
                    chunkRemaining = len
                    wholeBodyMode = false
                    return
                }
                200 -> {
                    // Сервер игнорирует Range: берём всё тело, пропускаем начало.
                    val body = resp.body
                    val bodyLen = body.contentLength()
                    if (bodyLen >= 0) total = bodyLen
                    val s = body.byteStream()
                    var toSkip = pos
                    try {
                        while (toSkip > 0) {
                            val skipped = s.skip(toSkip)
                            if (skipped <= 0) { if (s.read() < 0) break else toSkip-- } else toSkip -= skipped
                        }
                    } catch (e: IOException) { resp.close(); throw e }
                    response = resp
                    stream = s
                    wholeBodyMode = true
                    chunkRemaining = if (bodyLen >= 0) bodyLen - pos else Long.MAX_VALUE
                    return
                }
                403, 410 -> {
                    resp.close()
                    if (refreshedForThisChunk) throw HttpStatusException(resp.code)
                    refreshedForThisChunk = true
                    refreshSource()
                }
                416 -> {
                    resp.close()
                    // Запрошено за концом файла: если размер известен — это просто EOF.
                    if (total != UNKNOWN && pos >= total) { chunkRemaining = 0; end = total; return }
                    // Размер неизвестен, а мы уже читали с этого open() и дошли до конца: 416 на следующем куске — это EOF.
                    // total не выставляем: размер так и не подтверждён (загрузка в файл по-прежнему не сочтёт это «готовым»).
                    if (total == UNKNOWN && requestsSinceOpen > 1) { chunkRemaining = 0; end = pos; return }
                    throw HttpStatusException(416)
                }
                else -> {
                    val code = resp.code
                    resp.close()
                    throw HttpStatusException(code)
                }
            }
        }
    }

    private fun chunkEndFor(from: Long): Long {
        val size = chunkSizeFor?.invoke(requestsSinceOpen)?.coerceAtMost(source.chunkSize) ?: source.chunkSize
        val byChunk = from + size.coerceAtLeast(1)
        return if (end != UNKNOWN) minOf(byChunk, end) else byChunk
    }

    internal data class ContentRange(val first: Long, val last: Long, val total: Long?)

    companion object {
        const val UNKNOWN = -1L

        internal fun parseContentRange(header: String?): ContentRange? {
            if (header == null) return null
            val m = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""").matchEntire(header.trim()) ?: return null
            return ContentRange(m.groupValues[1].toLong(), m.groupValues[2].toLong(), m.groupValues[3].toLongOrNull())
        }
    }
}
