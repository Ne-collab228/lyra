package com.volna.music.player.source

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import okhttp3.Call
import java.io.IOException

/**
 * HTTP-источник ExoPlayer, читающий Range-кусками (см. [ChunkedRangeReader]).
 * Ожидает, что DataSpec уже разрешён [VolnaDataSpecResolver]: реальный URL, ключ кэша videoId:itag,
 * заголовки потока и [StreamTicket] в customData (для обновления ссылки на 403/410).
 */
class ChunkedHttpDataSource(
    private val client: Call.Factory,
    private val access: StreamAccess?,
    private val chunkSizeOverride: Long? = null,
    /** Политика размера Range-запроса и режим сети; null — фиксированный кусок из билета (~10 МБ). */
    private val traffic: (() -> BufferPolicy.Mode)? = null,
) : BaseDataSource(/* isNetwork = */ true) {

    private var reader: ChunkedRangeReader? = null
    private var currentSpec: DataSpec? = null
    private var uri: Uri? = null
    private var bytesToRead = C.LENGTH_UNSET.toLong()
    private var transferStarted = false

    override fun open(dataSpec: DataSpec): Long {
        currentSpec = dataSpec
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val ticket = dataSpec.customData as? StreamTicket
        val src = RangeSource(
            url = dataSpec.uri.toString(),
            headers = dataSpec.httpRequestHeaders,
            totalLength = ticket?.totalLength,
            chunkSize = chunkSizeOverride ?: ticket?.chunkSize ?: RangeSource.DEFAULT_CHUNK_SIZE,
            expiresAtMs = ticket?.expiresAtMs ?: 0L,
        )
        val bps = ticket?.bytesPerSecond ?: BufferPolicy.FALLBACK_BYTES_PER_SECOND
        val chunkPolicy: ((Int) -> Long)? = traffic?.let { mode -> { i -> BufferPolicy.chunkBytes(mode(), i, bps, src.chunkSize) } }
        val r = ChunkedRangeReader(
            client, src, if (ticket != null && access != null) access.refresherFor(ticket) else null,
            chunkSizeFor = chunkPolicy,
        )
        val available = try {
            r.open(dataSpec.position, if (dataSpec.length == C.LENGTH_UNSET.toLong()) ChunkedRangeReader.UNKNOWN else dataSpec.length)
        } catch (e: HttpStatusException) {
            r.close()
            throw HttpDataSource.InvalidResponseCodeException(e.code, e.message, e, emptyMap(), dataSpec, ByteArray(0))
        } catch (e: IOException) {
            r.close()
            throw HttpDataSource.HttpDataSourceException.createForIOException(e, dataSpec, HttpDataSource.HttpDataSourceException.TYPE_OPEN)
        }
        reader = r
        bytesToRead = if (available == ChunkedRangeReader.UNKNOWN) C.LENGTH_UNSET.toLong() else available
        transferStarted = true
        transferStarted(dataSpec)
        return bytesToRead
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesToRead == 0L) return C.RESULT_END_OF_INPUT
        val want = if (bytesToRead == C.LENGTH_UNSET.toLong()) length else minOf(length.toLong(), bytesToRead).toInt()
        val n = try {
            reader!!.read(buffer, offset, want)
        } catch (e: HttpStatusException) {
            throw HttpDataSource.InvalidResponseCodeException(e.code, e.message, e, emptyMap(), currentSpec!!, ByteArray(0))
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(e, currentSpec!!, HttpDataSource.HttpDataSourceException.TYPE_READ)
        }
        if (n < 0) return C.RESULT_END_OF_INPUT
        if (bytesToRead != C.LENGTH_UNSET.toLong()) bytesToRead -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        reader?.close()
        reader = null
        if (transferStarted) {
            transferStarted = false
            transferEnded()
        }
        uri = null
    }
}
