package com.volna.music.desktop.clip

import com.volna.music.desktop.audio.TrackBytes
import com.volna.music.player.source.ChunkedRangeReader
import com.volna.music.player.source.HttpStatusException
import com.volna.music.player.source.RangeSource
import com.volna.music.player.source.RangeSourceRefresher
import okhttp3.Call
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Байты видео клипа. Свой сетевой поток качает Range-кусками по [chunkSize] чуть вперёд ([ahead] кусков) и держит в памяти
 * не больше `ahead + 3` куска; на диск ничего не пишется. Декодер не ждёт запрос на границе куска, а после перемотки
 * начатое не там прерывается. Обновление ссылки (403/410, срок) и повтор при обрыве — в [ChunkedRangeReader].
 */
internal class ClipBytes(
    private val client: Call.Factory,
    source: RangeSource,
    private val refresher: RangeSourceRefresher?,
    private val chunkSize: Int = CHUNK,
    private val ahead: Int = AHEAD,
) : TrackBytes {
    private class Chunk(val index: Long, size: Int) {
        val data = ByteArray(size)
        var filled = 0
        var done = false
    }

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val chunks = HashMap<Long, Chunk>()
    private var wanted = 0L
    private var total: Long? = source.totalLength
    private var failure: IOException? = null
    private var fetching = -1L
    @Volatile private var cancel = false
    @Volatile private var closed = false
    @Volatile private var call: Call? = null

    private val reader = ChunkedRangeReader(
        // свой список вызовов: запрос можно прервать из потока декодера
        client = object : Call.Factory {
            override fun newCall(request: Request): Call {
                if (closed || cancel) throw IOException("Прервано")
                return client.newCall(request).also { call = it; if (closed || cancel) it.cancel() }
            }
        },
        initial = source.copy(chunkSize = chunkSize.toLong()),
        refresher = refresher,
    )

    private val thread = Thread(::fetchLoop, "lyra-clip-net").apply { isDaemon = true; priority = Thread.MIN_PRIORITY + 1; start() }

    /** Для тестов: байт занято кусками сейчас. */
    val bufferedBytes: Int get() = lock.withLock { chunks.values.sumOf { it.data.size } }

    /** Размер файла; если ссылка его не сообщила, ждём первый ответ сервера. */
    override val length: Long?
        get() = lock.withLock {
            while (total == null && failure == null && !closed && chunks[0L].let { it == null || (it.filled == 0 && !it.done) }) {
                changed.await(100, TimeUnit.MILLISECONDS)
            }
            total
        }

    override val mimeType: String? = null

    override fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int = lock.withLock {
        while (true) {
            if (closed) throw IOException("Источник закрыт")
            total?.let { if (position >= it) return@withLock -1 }
            val index = position / chunkSize
            if (wanted != index) {
                wanted = index
                if (fetching >= 0 && fetching !in index..index + ahead) interrupt()
                changed.signalAll()
            }
            val chunk = chunks[index]
            val from = (position - index * chunkSize).toInt()
            if (chunk != null) {
                if (from < chunk.filled) {
                    val n = minOf(count, chunk.filled - from)
                    System.arraycopy(chunk.data, from, buffer, offset, n)
                    return@withLock n
                }
                if (chunk.done) return@withLock -1
            }
            failure?.let { throw IOException(it.message, it) }
            changed.await(100, TimeUnit.MILLISECONDS)
        }
        @Suppress("UNREACHABLE_CODE") -1
    }

    /** Под замком: прервать начатый запрос — читать теперь будут в другом месте. */
    private fun interrupt() {
        cancel = true
        call?.cancel()
    }

    /** Под замком: следующий отсутствующий кусок из окна чтения или null. */
    private fun next(): Long? {
        for (i in wanted..wanted + ahead) {
            if (total?.let { i * chunkSize >= it } == true) return null
            if (i !in chunks) return i
        }
        return null
    }

    private fun fetchLoop() {
        try {
            while (!closed) {
                val chunk = lock.withLock {
                    var index = next()
                    while (index == null && !closed) { changed.await(500, TimeUnit.MILLISECONDS); index = next() }
                    if (closed) return
                    // начало файла (заголовок) держим всегда, остальное — только вокруг места чтения
                    chunks.keys.retainAll { it == 0L || it in wanted - 1..wanted + ahead }
                    fetching = index!!
                    cancel = false
                    Chunk(index, chunkSize).also { chunks[index] = it }
                }
                try {
                    fetch(chunk)
                } catch (e: Throwable) {
                    lock.withLock {
                        chunks.remove(chunk.index)
                        // прерванный нарочно запрос — не ошибка
                        if (!cancel && !closed) failure = e as? IOException ?: IOException(e.javaClass.simpleName, e)
                        fetching = -1
                        changed.signalAll()
                    }
                    if (failure != null) return
                }
            }
        } catch (_: InterruptedException) {
        } catch (e: Throwable) {
            lock.withLock { failure = IOException(e.javaClass.simpleName, e); changed.signalAll() }
        } finally {
            reader.close()
        }
    }

    private fun fetch(chunk: Chunk) {
        val start = chunk.index * chunkSize
        val part = ByteArray(16 * 1024)
        try {
            reader.open(start, chunkSize.toLong())
            while (true) {
                val space = chunkSize - chunk.filled
                if (space == 0) break
                val n = reader.read(part, 0, minOf(part.size, space))
                if (n < 0) break
                if (closed || cancel) throw IOException("Прервано")
                lock.withLock {
                    System.arraycopy(part, 0, chunk.data, chunk.filled, n)
                    chunk.filled += n
                    if (total == null) total = reader.knownTotal
                    changed.signalAll()
                }
            }
        } catch (e: HttpStatusException) {
            // запрошено ровно за концом файла, когда размер заранее неизвестен
            if (e.code != 416 || start == 0L) throw e
        } finally {
            reader.close()
        }
        lock.withLock {
            chunk.done = true
            if (total == null) total = reader.knownTotal ?: if (chunk.filled < chunkSize) start + chunk.filled else null
            fetching = -1
            changed.signalAll()
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        call?.cancel()
        lock.withLock { chunks.clear(); changed.signalAll() }
    }

    companion object {
        /** Размер Range-запроса; байты отдаются декодеру по мере прихода, так что на старт он не влияет. */
        const val CHUNK = 2 * 1024 * 1024
        const val AHEAD = 1
    }
}
