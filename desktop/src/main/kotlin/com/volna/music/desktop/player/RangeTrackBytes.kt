package com.volna.music.desktop.player

import com.volna.music.desktop.audio.TrackBytes
import com.volna.music.domain.StreamInfo
import com.volna.music.player.source.ChunkedRangeReader
import com.volna.music.player.source.RangeSource
import com.volna.music.player.source.RangeSourceRefresher
import okhttp3.Call
import java.io.IOException

/** Ссылку обновили, но формат (itag) теперь другой: продолжить тот же файл нельзя, трек надо открыть заново с той же позиции. */
class StreamChangedException(message: String) : IOException(message)

/**
 * Байты потока для аудио-движка: произвольный доступ поверх общего [ChunkedRangeReader] (Range-куски, обновление ссылки
 * на 403/410, повтор при обрыве). Первый кусок маленький (~4 с звука, быстрый старт), следующие — по ~20 секунд звука, как в Android.
 */
class RangeTrackBytes(
    client: Call.Factory,
    info: StreamInfo,
    refresher: RangeSourceRefresher?,
) : TrackBytes {
    private val bytesPerSecond = (info.bitrate / 8L).coerceAtLeast(0L)
    private val reader = ChunkedRangeReader(
        client = client,
        initial = RangeSource(info.url, info.requestHeaders, info.contentLength, info.chunkSize, info.expiresAtMs),
        refresher = refresher,
        chunkSizeFor = { i ->
            val seconds = if (i == 0) 4 else 20
            val floor = if (i == 0) 80L * 1024 else 256L * 1024
            (bytesPerSecond * seconds).coerceAtLeast(floor).coerceAtMost(info.chunkSize)
        },
    )
    override val length: Long? = info.contentLength
    override val mimeType: String? = info.mimeType
    private var pos = -1L
    @Volatile private var closed = false

    @Synchronized
    override fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int {
        if (closed) throw IOException("Источник закрыт")
        try {
            if (position != pos) { reader.open(position); pos = position }
            val n = reader.read(buffer, offset, count)
            if (n > 0) pos += n
            return n
        } catch (e: IOException) {
            pos = -1L
            if (closed) throw IOException("Источник закрыт", e)
            throw e
        } finally {
            // close() мог прийти из другого потока посреди запроса: ответ, полученный уже после него, нельзя оставлять открытым
            if (closed) reader.close()
        }
    }

    override fun close() {
        closed = true
        reader.close()
    }
}
