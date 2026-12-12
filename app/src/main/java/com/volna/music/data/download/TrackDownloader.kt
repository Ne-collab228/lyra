package com.volna.music.data.download

import com.volna.music.domain.StreamInfo
import com.volna.music.player.source.ChunkedRangeReader
import com.volna.music.player.source.HttpStatusException
import com.volna.music.player.source.RangeSourceRefresher
import com.volna.music.player.source.toRangeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.Call
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.coroutines.coroutineContext

/** Ошибка, после которой повторять бессмысленно (404, переполнение лимита и т.п.). */
open class PermanentDownloadException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Достигнут лимит памяти приложения. */
class StorageLimitException : PermanentDownloadException("Достигнут лимит памяти для загрузок")

data class DownloadResult(val file: File, val info: StreamInfo, val bytes: Long)

/**
 * Загрузка одного трека в файл Range-кусками ([ChunkedRangeReader]) с докачкой.
 * Без Android: проверяется на MockWebServer.
 *
 *  - URL запрашивается прямо перед загрузкой (`resolve(false)`), после 403/410 — `resolve(true)` (invalidate + новый resolve);
 *  - обрыв → пауза с экспоненциальным backoff и докачка с `Range: bytes=<уже скачано>-` (до [maxAttempts] попыток);
 *  - частичный файл `.part` переиспользуется только при том же itag (иначе качаем заново);
 *  - итоговый размер сверяется с `contentLength`.
 */
class TrackDownloader(
    private val client: Call.Factory,
    private val maxAttempts: Int = 4,
    private val backoffBaseMs: Long = 2_000L,
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
) {
    /**
     * @param partFile стабильный путь частичного файла
     * @param partialItag itag, с которым начат [partFile] (из БД), или null
     * @param finalFile итоговый файл по полученному StreamInfo (расширение по mimeType)
     * @param maxBytes лимит на размер этого файла в байтах (0 — без лимита)
     * @param onProgress (скачано, всего или -1); вызывается из потока загрузки, должен быть быстрым
     * @param onStarted вызывается после каждого resolve с актуальным StreamInfo (чтобы сохранить itag частичного файла)
     */
    suspend fun download(
        resolve: suspend (forceRefresh: Boolean) -> StreamInfo,
        partFile: File,
        partialItag: Int?,
        finalFile: (StreamInfo) -> File,
        maxBytes: Long = 0L,
        onStarted: (StreamInfo) -> Unit = {},
        onProgress: (bytes: Long, total: Long) -> Unit = { _, _ -> },
    ): DownloadResult {
        var force = false
        var attempt = 0
        var lastError: IOException? = null
        var triedMuxedRetry = false
        var knownItag = partialItag
        while (attempt < maxAttempts) {
            coroutineContext.ensureActive()
            if (attempt > 0) sleeper(backoffBaseMs shl (attempt - 1).coerceAtMost(6))
            attempt++
            try {
                var info = resolve(force)
                force = false
                // Muxed itag 18 (видео+аудио) для загрузки нежелателен: один раз пробуем получить другой поток.
                if (info.itag == MUXED_ITAG && !triedMuxedRetry) {
                    triedMuxedRetry = true
                    info = resolve(true)
                }
                if (knownItag != null && knownItag != info.itag) partFile.delete()
                knownItag = info.itag
                onStarted(info)
                return withContext(Dispatchers.IO) {
                    val job = coroutineContext[Job]!!
                    val calls = java.util.concurrent.CopyOnWriteArrayList<Call>()
                    val tracking = Call.Factory { req -> client.newCall(req).also { calls.add(it) } }
                    // Блокирующее чтение не реагирует на отмену корутины — обрываем HTTP-вызовы сами.
                    val handle = job.invokeOnCompletion { cause -> if (cause != null) calls.forEach { it.cancel() } }
                    try {
                        fetch(info, resolve, partFile, finalFile(info), maxBytes, onProgress, tracking) { job.ensureActive() }
                    } catch (e: IOException) {
                        // Отмена обрывает вызов IOException-ом — наружу должна выйти именно отмена.
                        job.ensureActive()
                        throw e
                    } finally {
                        handle.dispose()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: PermanentDownloadException) {
                throw e
            } catch (e: HttpStatusException) {
                when (e.code) {
                    403, 410 -> { force = true; lastError = e }   // URL протух / сменился IP
                    404, 401, 400 -> throw PermanentDownloadException("Трек недоступен (HTTP ${e.code})", e)
                    else -> lastError = e                       // 416, 429, 5xx — повторим с докачкой
                }
                if (e.code == 416) partFile.delete()
            } catch (e: IOException) {
                lastError = e
            }
        }
        throw lastError ?: IOException("Не удалось скачать трек")
    }

    private fun fetch(
        info: StreamInfo,
        resolve: suspend (Boolean) -> StreamInfo,
        partFile: File,
        target: File,
        maxBytes: Long,
        onProgress: (Long, Long) -> Unit,
        calls: Call.Factory,
        checkActive: () -> Unit,
    ): DownloadResult {
        partFile.parentFile?.mkdirs()
        var offset = if (partFile.exists()) partFile.length() else 0L
        info.contentLength?.let { total ->
            if (offset > total) { partFile.delete(); offset = 0 }
            if (maxBytes > 0 && total > maxBytes) throw StorageLimitException()
        }
        val refresher = RangeSourceRefresher {
            // Ссылка протухла прямо в процессе: берём свежую ТОГО ЖЕ itag, иначе докачка склеит разные потоки.
            val fresh = runBlocking { resolve(true) }
            if (fresh.itag != info.itag) throw IOException("После обновления ссылки сменился itag (${info.itag} → ${fresh.itag})")
            fresh.toRangeSource()
        }
        val reader = ChunkedRangeReader(calls, info.toRangeSource(), refresher)
        try {
            val remaining = reader.open(offset)
            val total = info.contentLength ?: if (remaining >= 0) offset + remaining else -1L
            if (maxBytes > 0 && total > maxBytes) throw StorageLimitException()
            onProgress(offset, total)
            FileOutputStream(partFile, /* append = */ true).use { out ->
                val buf = ByteArray(64 * 1024)
                var written = offset
                var lastReport = 0L
                while (true) {
                    checkActive()
                    val n = reader.read(buf, 0, buf.size)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    written += n
                    if (maxBytes > 0 && written > maxBytes) throw StorageLimitException()
                    if (written - lastReport >= PROGRESS_STEP) { lastReport = written; onProgress(written, total) }
                }
                out.fd.sync()
            }
        } finally {
            reader.close()
        }
        checkActive()
        val size = partFile.length()
        // Размер должен быть подтверждён (StreamInfo или Content-Range/Length): иначе ранний EOF неотличим от конца файла.
        val expected = info.contentLength ?: reader.knownTotal
            ?: throw IOException("Длина файла неизвестна: загрузка не подтверждена (получено $size байт)")
        if (size != expected) {
            partFile.delete()
            throw IOException("Размер файла не совпал: $size вместо $expected")
        }
        if (size == 0L) { partFile.delete(); throw IOException("Пустой ответ") }
        checkActive() // после отмены (REPLACE) старый воркер не должен подменять итоговый файл
        target.parentFile?.mkdirs()
        if (target.exists()) target.delete()
        if (!partFile.renameTo(target)) throw IOException("Не удалось сохранить файл ${target.name}")
        onProgress(size, size)
        return DownloadResult(target, info, size)
    }

    companion object {
        private const val MUXED_ITAG = 18
        private const val PROGRESS_STEP = 128 * 1024L

        fun extensionFor(mimeType: String): String = when {
            mimeType.contains("webm", ignoreCase = true) -> "webm"
            mimeType.contains("mp4", ignoreCase = true) || mimeType.contains("m4a", ignoreCase = true) -> "m4a"
            mimeType.contains("ogg", ignoreCase = true) -> "ogg"
            else -> "audio"
        }
    }
}
