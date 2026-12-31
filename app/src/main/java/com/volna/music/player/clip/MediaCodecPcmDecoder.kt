package com.volna.music.player.clip

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import com.volna.music.data.stream.PcmDecoder
import java.io.IOException
import java.nio.ByteOrder

/** Звук клипа и песни для сравнения: системные MediaExtractor и MediaCodec, из памяти, мимо плеера и диска. */
class MediaCodecPcmDecoder : PcmDecoder {
    override fun decode(data: ByteArray, sink: (samples: FloatArray, count: Int, sampleRate: Int) -> Unit) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(MemorySource(data))
            val index = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
            } ?: throw IOException("В файле нет аудиопотока")
            extractor.selectTrack(index)
            val format = extractor.getTrackFormat(index)
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()
            drain(extractor, codec, sink)
        } finally {
            runCatching { codec?.stop() }
            codec?.release()
            extractor.release()
        }
    }

    private fun drain(extractor: MediaExtractor, codec: MediaCodec, sink: (FloatArray, Int, Int) -> Unit) {
        val info = MediaCodec.BufferInfo()
        var output = codec.outputFormat
        var mono = FloatArray(0)
        var inputDone = false
        var idle = 0
        while (true) {
            if (!inputDone) {
                val input = codec.dequeueInputBuffer(TIMEOUT_US)
                if (input >= 0) {
                    val size = extractor.readSampleData(codec.getInputBuffer(input)!!, 0)
                    if (size < 0) {
                        codec.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(input, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val out = codec.dequeueOutputBuffer(info, TIMEOUT_US)
            if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                output = codec.outputFormat
                continue
            }
            if (out < 0) {
                // декодер молчит и не заканчивает — не крутимся вечно
                if (inputDone && ++idle > MAX_IDLE) throw IOException("Декодер звука завис")
                continue
            }
            idle = 0
            val channels = output.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            val rate = output.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val floats = output.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                output.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
            val buffer = codec.getOutputBuffer(out)!!.order(ByteOrder.nativeOrder())
            buffer.position(info.offset)
            buffer.limit(info.offset + info.size)
            val count = info.size / (if (floats) 4 else 2) / channels
            if (mono.size < count) mono = FloatArray(count)
            if (floats) {
                val samples = buffer.asFloatBuffer()
                for (i in 0 until count) {
                    var sum = 0f
                    for (c in 0 until channels) sum += samples.get()
                    mono[i] = sum / channels
                }
            } else {
                val samples = buffer.asShortBuffer()
                for (i in 0 until count) {
                    var sum = 0f
                    for (c in 0 until channels) sum += samples.get() / 32768f
                    mono[i] = sum / channels
                }
            }
            codec.releaseOutputBuffer(out, false)
            if (count > 0) sink(mono, count, rate)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
        }
    }

    private class MemorySource(private val data: ByteArray) : MediaDataSource() {
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position >= data.size) return -1
            val n = minOf(size.toLong(), data.size - position).toInt()
            System.arraycopy(data, position.toInt(), buffer, offset, n)
            return n
        }

        override fun getSize(): Long = data.size.toLong()

        override fun close() = Unit
    }

    private companion object {
        const val TIMEOUT_US = 10_000L
        const val MAX_IDLE = 300
    }
}
