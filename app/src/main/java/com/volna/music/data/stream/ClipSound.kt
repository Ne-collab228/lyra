package com.volna.music.data.stream

import com.volna.music.player.source.ChunkedRangeReader
import com.volna.music.player.source.RangeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.coroutines.CoroutineContext

/** Декодер целого звукового файла из памяти в моно PCM: свой на каждой платформе. Блокирует поток. */
fun interface PcmDecoder {
    /** [sink] получает отсчёты кусками: буфер (переиспользуется), сколько в нём занято и частота. */
    fun decode(data: ByteArray, sink: (samples: FloatArray, count: Int, sampleRate: Int) -> Unit)
}

/** Сравнивает звук песни и клипа. */
fun interface ClipAligner {
    /** null — уверенности нет. Сетевые ошибки и ошибки разбора бросаются. */
    suspend fun align(song: RangeSource, clip: RangeSource): ClipAlignment?
}

/** Обе дорожки качаются Range-кусками только в память, декодируются и сравниваются [ClipAlign]. */
class SoundClipAligner(private val client: Call.Factory, private val decoder: PcmDecoder) : ClipAligner {
    /** Один расчёт за раз и один поток: процессор остаётся музыке и интерфейсу. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val compute = Dispatchers.Default.limitedParallelism(1)

    override suspend fun align(song: RangeSource, clip: RangeSource): ClipAlignment? {
        val (songData, clipData) = coroutineScope {
            val a = async(Dispatchers.IO) { download(song, coroutineContext) }
            val b = async(Dispatchers.IO) { download(clip, coroutineContext) }
            a.await() to b.await()
        }
        return withContext(compute) {
            val context = coroutineContext
            lowPriority {
                val first = print(songData, context)
                val second = print(clipData, context)
                ClipAlign.align(first, second) { context.ensureActive() }
            }
        }
    }

    private fun download(source: RangeSource, context: CoroutineContext): ByteArray {
        if ((source.totalLength ?: 0) > MAX_BYTES) throw IOException("Звук слишком велик для сравнения")
        val reader = ChunkedRangeReader(client, source.copy(chunkSize = CHUNK))
        val out = ByteArrayOutputStream(source.totalLength?.toInt() ?: CHUNK.toInt())
        val buffer = ByteArray(32 * 1024)
        try {
            reader.open(0)
            while (true) {
                context.ensureActive()
                val n = reader.read(buffer, 0, buffer.size)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > MAX_BYTES) throw IOException("Звук слишком велик для сравнения")
            }
        } finally {
            reader.close()
        }
        return out.toByteArray()
    }

    private fun print(data: ByteArray, context: CoroutineContext): AudioPrint {
        var builder: AudioPrintBuilder? = null
        decoder.decode(data) { samples, count, rate ->
            context.ensureActive()
            (builder ?: AudioPrintBuilder(rate).also { builder = it }).add(samples, count)
        }
        return builder?.build() ?: throw IOException("Звук не декодирован")
    }

    private inline fun <T> lowPriority(block: () -> T): T {
        val thread = Thread.currentThread()
        val before = thread.priority
        thread.priority = Thread.MIN_PRIORITY + 1
        return try {
            block()
        } finally {
            thread.priority = before
        }
    }

    private companion object {
        const val CHUNK = 1L shl 20
        /** Около 15 минут при 128 кбит/с. */
        const val MAX_BYTES = 15 * 1024 * 1024
    }
}
