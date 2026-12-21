package com.volna.music.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Проходной AudioProcessor: байты на выходе == байтам на входе. Пока [enabled], складывает моно-даунмикс в
 * кольцевой буфер (без аллокаций на аудио-потоке); анализ идёт в другом потоке через [snapshot].
 * Выключен (никто не смотрит экран «Волна») — только копирование буфера.
 */
@Singleton
class LevelsAudioProcessor @Inject constructor() : BaseAudioProcessor() {
    @Volatile var enabled: Boolean = false
    @Volatile var sampleRate: Int = 44_100; private set
    @Volatile private var writePos = 0L // число записанных моно-сэмплов
    private val ring = FloatArray(RING)
    private var channels = 2
    private var float = false

    /** Сколько моно-сэмплов записано всего: по изменению читатель понимает, что звук идёт. */
    val written: Long get() = writePos

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        return when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT -> {
                channels = inputAudioFormat.channelCount.coerceAtLeast(1)
                float = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
                sampleRate = inputAudioFormat.sampleRate
                inputAudioFormat
            }
            else -> AudioFormat.NOT_SET // не PCM16/float: процессор неактивен
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        if (enabled) record(inputBuffer)
        replaceOutputBuffer(size).put(inputBuffer).flip()
    }

    private fun record(buf: ByteBuffer) {
        val bytesPerSample = if (float) 4 else 2
        val frame = bytesPerSample * channels
        val frames = buf.remaining() / frame
        val order = buf.order()
        buf.order(ByteOrder.nativeOrder())
        var pos = buf.position()
        var w = writePos
        val inv = 1f / channels
        for (f in 0 until frames) {
            var sum = 0f
            for (c in 0 until channels) {
                sum += if (float) buf.getFloat(pos) else buf.getShort(pos) * (1f / 32768f)
                pos += bytesPerSample
            }
            ring[(w and MASK).toInt()] = sum * inv
            w++
        }
        buf.order(order)
        writePos = w
    }

    /** Копирует последние [out].size сэмплов (в порядке времени); false — данных ещё не хватает. */
    fun snapshot(out: FloatArray): Boolean {
        val end = writePos
        val n = out.size
        if (end < n) return false
        val start = end - n
        for (i in 0 until n) out[i] = ring[((start + i) and MASK).toInt()]
        return true
    }

    override fun onReset() {
        writePos = 0
    }

    private companion object {
        const val RING = 4096
        const val MASK = (RING - 1).toLong()
    }
}
