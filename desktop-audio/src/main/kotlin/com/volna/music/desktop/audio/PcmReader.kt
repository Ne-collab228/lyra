package com.volna.music.desktop.audio

/**
 * Декодирует весь звук [bytes] в моно PCM 48 кГц и отдаёт кусками: для сравнения звука клипа и песни, не для вывода.
 * Блокирует вызывающий поток. [onSamples] получает буфер и число занятых в нём отсчётов; буфер переиспользуется,
 * вернуть false — дальше не нужно.
 */
object PcmReader {
    const val SAMPLE_RATE = FfmpegDecoder.OUT_RATE

    fun readMono(bytes: TrackBytes, onSamples: (samples: FloatArray, count: Int) -> Boolean) {
        val decoder = FfmpegDecoder(bytes)
        try {
            decoder.open()
            var mono = FloatArray(0)
            while (decoder.next()) {
                val count = decoder.frames
                if (mono.size < count) mono = FloatArray(count)
                val stereo = decoder.buf
                for (i in 0 until count) mono[i] = (stereo[2 * i] + stereo[2 * i + 1]) * 0.5f
                if (!onSamples(mono, count)) break
            }
        } finally {
            decoder.close()
        }
    }
}
