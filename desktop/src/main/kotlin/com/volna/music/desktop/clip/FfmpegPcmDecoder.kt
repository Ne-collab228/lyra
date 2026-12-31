package com.volna.music.desktop.clip

import com.volna.music.data.stream.PcmDecoder
import com.volna.music.desktop.audio.PcmReader
import com.volna.music.desktop.audio.TrackBytes

/** Звук клипа и песни для сравнения: тот же FFmpeg, что у аудиодвижка, из памяти. */
class FfmpegPcmDecoder : PcmDecoder {
    override fun decode(data: ByteArray, sink: (samples: FloatArray, count: Int, sampleRate: Int) -> Unit) {
        PcmReader.readMono(MemoryBytes(data)) { samples, count ->
            sink(samples, count, PcmReader.SAMPLE_RATE)
            true
        }
    }

    private class MemoryBytes(private val data: ByteArray) : TrackBytes {
        override val length: Long = data.size.toLong()
        override val mimeType: String? = null

        override fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int {
            if (position >= data.size) return -1
            val n = minOf(count.toLong(), data.size - position).toInt()
            System.arraycopy(data, position.toInt(), buffer, offset, n)
            return n
        }

        override fun close() = Unit
    }
}
