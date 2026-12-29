package com.volna.music.desktop.audio

import org.bytedeco.ffmpeg.avcodec.AVCodecContext
import org.bytedeco.ffmpeg.avcodec.AVPacket
import org.bytedeco.ffmpeg.avformat.AVFormatContext
import org.bytedeco.ffmpeg.avformat.AVIOContext
import org.bytedeco.ffmpeg.avformat.AVStream
import org.bytedeco.ffmpeg.avformat.Read_packet_Pointer_BytePointer_int
import org.bytedeco.ffmpeg.avformat.Seek_Pointer_long_int
import org.bytedeco.ffmpeg.avutil.AVChannelLayout
import org.bytedeco.ffmpeg.avutil.AVFrame
import org.bytedeco.ffmpeg.global.avcodec
import org.bytedeco.ffmpeg.global.avformat
import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.ffmpeg.global.swresample
import org.bytedeco.ffmpeg.swresample.SwrContext
import org.bytedeco.javacpp.BytePointer
import org.bytedeco.javacpp.FloatPointer
import org.bytedeco.javacpp.Pointer
import org.bytedeco.javacpp.PointerPointer
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Декодер одного трека: [TrackBytes] -> FFmpeg (AVIO с произвольным доступом) -> PCM float 48 кГц стерео, interleaved.
 * Не потокобезопасен: все вызовы делает один поток-декодер; [abort] можно вызвать из любого потока.
 */
internal class FfmpegDecoder(private val bytes: TrackBytes) {
    private val aborted = AtomicBoolean(false)

    private var fmt: AVFormatContext? = null
    private var pb: AVIOContext? = null
    private var codec: AVCodecContext? = null
    private var swr: SwrContext? = null
    private var packet: AVPacket? = null
    private var frame: AVFrame? = null
    private var stream: AVStream? = null
    private var streamIndex = -1
    private var readCb: Read_packet_Pointer_BytePointer_int? = null
    private var seekCb: Seek_Pointer_long_int? = null
    private var outLayout: AVChannelLayout? = null

    private val ioBuf = ByteArray(IO_CHUNK)
    private var ioPos = 0L
    @Volatile private var ioError: IOException? = null

    private var outPtr: BytePointer? = null
    private val outPtrPtr = PointerPointer<Pointer>(1)
    private var outCapacityFrames = 0

    private var sourceEof = false
    private var drained = false

    /** Следующий кадр на выходе (в сэмплах 48 кГц от начала трека). -1 пока не известно. */
    private var nextOutFrame = -1L
    private var dropBefore = 0L

    var durationMs: Long? = null; private set
    var codecName: String? = null; private set
    var sampleRateHz: Int = 0; private set
    var bitrateKbps: Int? = null; private set

    /** Результат [next]: [frames] стерео-кадров в [buf] (interleaved), начиная с индекса 0. */
    var buf = FloatArray(0); private set
    var frames = 0; private set
    var lastError: String? = null; private set

    fun abort() { aborted.set(true) }

    @Throws(IOException::class)
    fun open() {
        avutil.av_log_set_level(avutil.AV_LOG_QUIET)
        val read = synchronized(CallbackSlots) {
            object : Read_packet_Pointer_BytePointer_int() {
                override fun call(opaque: Pointer?, buf: BytePointer?, bufSize: Int): Int {
                    if (aborted.get()) return AVERROR_EXIT
                    return try {
                        val n = bytes.read(ioPos, ioBuf, 0, minOf(bufSize, ioBuf.size))
                        if (n < 0) return avutil.AVERROR_EOF()
                        if (n == 0) return AVERROR_EIO
                        buf!!.put(ioBuf, 0, n)
                        ioPos += n
                        n
                    } catch (e: IOException) {
                        ioError = e
                        AVERROR_EIO
                    } catch (e: Throwable) {
                        ioError = IOException(e.message ?: e.javaClass.simpleName, e)
                        AVERROR_EIO
                    }
                }
            }
        }
        val seek = synchronized(CallbackSlots) {
            object : Seek_Pointer_long_int() {
                override fun call(opaque: Pointer?, offset: Long, whence: Int): Long {
                    val w = whence and AVSEEK_FORCE.inv()
                    return when (w) {
                        AVSEEK_SIZE -> bytes.length ?: -1L
                        SEEK_SET -> { ioPos = offset; offset }
                        SEEK_CUR -> { ioPos += offset; ioPos }
                        SEEK_END -> {
                            val len = bytes.length ?: return -1L
                            ioPos = len + offset; ioPos
                        }
                        else -> -1L
                    }
                }
            }
        }
        readCb = read; seekCb = seek
        try {
            val seekable = bytes.length != null
            val ioBuffer = BytePointer(avutil.av_malloc(IO_BUFFER.toLong()))
            val ctxPb = avformat.avio_alloc_context(ioBuffer, IO_BUFFER, 0, null, read, null, if (seekable) seek else null)
                ?: throw IOException("avio_alloc_context failed")
            pb = ctxPb
            val ctx = avformat.avformat_alloc_context()
            ctx.pb(ctxPb)
            ctx.flags(ctx.flags() or AVFMT_FLAG_CUSTOM_IO)
            fmt = ctx
            // пробинг по небольшому объёму: быстрый старт по сети
            val opts = org.bytedeco.ffmpeg.avutil.AVDictionary(null)
            avutil.av_dict_set(opts, "probesize", System.getProperty("lyra.probesize") ?: "65536", 0)
            avutil.av_dict_set(opts, "analyzeduration", System.getProperty("lyra.analyze") ?: "200000", 0)
            var r = avformat.avformat_open_input(ctx, null as String?, null, opts)
            avutil.av_dict_free(opts)
            if (r < 0) throw fail("open_input", r)
            // avformat_open_input при ошибке освобождает ctx сам; при успехе ctx остаётся тем же
            r = avformat.avformat_find_stream_info(ctx, null as org.bytedeco.ffmpeg.avutil.AVDictionary?)
            if (r < 0) throw fail("find_stream_info", r)
            val idx = avformat.av_find_best_stream(ctx, avutil.AVMEDIA_TYPE_AUDIO, -1, -1, null as org.bytedeco.ffmpeg.avcodec.AVCodec?, 0)
            if (idx < 0) throw IOException("В файле нет аудиопотока")
            streamIndex = idx
            val st = ctx.streams(idx)
            stream = st
            val par = st.codecpar()
            val dec = avcodec.avcodec_find_decoder(par.codec_id()) ?: throw IOException("Нет декодера для кодека ${par.codec_id()}")
            val cc = avcodec.avcodec_alloc_context3(dec) ?: throw IOException("avcodec_alloc_context3 failed")
            codec = cc
            r = avcodec.avcodec_parameters_to_context(cc, par)
            if (r < 0) throw fail("parameters_to_context", r)
            r = avcodec.avcodec_open2(cc, dec, null as org.bytedeco.ffmpeg.avutil.AVDictionary?)
            if (r < 0) throw fail("avcodec_open2", r)
            packet = avcodec.av_packet_alloc()
            frame = avutil.av_frame_alloc()

            codecName = avcodec.avcodec_get_name(par.codec_id())?.string
            sampleRateHz = cc.sample_rate().takeIf { it > 0 } ?: par.sample_rate()
            if (sampleRateHz <= 0) throw IOException("Неизвестная частота дискретизации")
            val tbDur = if (st.duration() != AV_NOPTS) st.duration() * 1000.0 * st.time_base().num() / st.time_base().den() else Double.NaN
            durationMs = when {
                !tbDur.isNaN() && tbDur > 0 -> tbDur.toLong()
                ctx.duration() != AV_NOPTS && ctx.duration() > 0 -> ctx.duration() / 1000
                else -> null
            }
            val br = par.bit_rate().takeIf { it > 0 } ?: ctx.bit_rate()
            bitrateKbps = when {
                br > 0 -> (br / 1000).toInt()
                durationMs != null && bytes.length != null && durationMs!! > 0 -> (bytes.length!! * 8 / durationMs!!).toInt()
                else -> null
            }
            initResampler()
        } catch (e: Throwable) {
            close()
            throw e as? IOException ?: IOException(e.message ?: e.javaClass.simpleName, e)
        }
    }

    private fun initResampler() {
        swr?.let { swresample.swr_free(it) }
        val cc = codec!!
        val out = outLayout ?: AVChannelLayout().also { avutil.av_channel_layout_default(it, 2); outLayout = it }
        val sw = SwrContext(null)
        val r = swresample.swr_alloc_set_opts2(sw, out, avutil.AV_SAMPLE_FMT_FLT, OUT_RATE, cc.ch_layout(), cc.sample_fmt(), cc.sample_rate(), 0, null)
        if (r < 0) throw fail("swr_alloc_set_opts2", r)
        val ri = swresample.swr_init(sw)
        if (ri < 0) throw fail("swr_init", ri)
        swr = sw
    }

    private fun fail(what: String, code: Int): IOException {
        ioError?.let { return it }
        if (aborted.get()) return IOException("Прервано")
        val b = ByteArray(128)
        avutil.av_strerror(code, b, b.size.toLong())
        val msg = String(b).trimEnd('\u0000')
        return IOException("FFmpeg $what: $msg ($code)")
    }

    /** Перемотка: следующий выданный кадр будет точно на [ms] (или конец потока). */
    @Throws(IOException::class)
    fun seek(ms: Long) {
        val st = stream ?: throw IOException("closed")
        val tb = st.time_base()
        val startTime = if (st.start_time() != AV_NOPTS) st.start_time() else 0L
        val ts = startTime + Math.floorDiv(ms * tb.den(), 1000L * tb.num())
        sourceEof = false; drained = false
        dropBefore = ms * OUT_RATE / 1000
        nextOutFrame = -1
        val r = avformat.av_seek_frame(fmt, streamIndex, ts, AVSEEK_FLAG_BACKWARD)
        if (r < 0) {
            ioError?.let { throw it }
            if (aborted.get()) throw IOException("Прервано")
            if (bytes.length == null) throw fail("seek (источник без длины не перематывается)", r)
            // seek за конец файла: считаем концом потока
            sourceEof = true; drained = true
        }
        avcodec.avcodec_flush_buffers(codec)
        initResampler()
    }

    /** Декодирует следующий кусок в [buf]/[frames]. false = конец потока. */
    @Throws(IOException::class)
    fun next(): Boolean {
        while (true) {
            if (aborted.get()) throw IOException("Прервано")
            if (drained) return false
            val fr = frame!!
            val r = avcodec.avcodec_receive_frame(codec, fr)
            if (r == 0) {
                if (convert(fr)) return true
                continue
            }
            if (r == AVERROR_EAGAIN) {
                feed()
                continue
            }
            if (r == avutil.AVERROR_EOF()) {
                drained = true
                return flushResampler()
            }
            if (aborted.get()) throw IOException("Прервано")
            // повреждённый кадр: пропускаем, как это делает ffmpeg
            if (r == AVERROR_INVALIDDATA) continue
            throw fail("receive_frame", r)
        }
    }

    private fun feed() {
        val pk = packet!!
        if (sourceEof) {
            avcodec.avcodec_send_packet(codec, null as AVPacket?)
            return
        }
        val r = avformat.av_read_frame(fmt, pk)
        if (r < 0) {
            if (r == avutil.AVERROR_EOF() || avformat.avio_feof(pb) != 0 && ioError == null) {
                sourceEof = true
                avcodec.avcodec_send_packet(codec, null as AVPacket?)
                return
            }
            throw fail("read_frame", r)
        }
        try {
            if (pk.stream_index() == streamIndex) {
                val s = avcodec.avcodec_send_packet(codec, pk)
                if (s < 0 && s != AVERROR_EAGAIN && s != avutil.AVERROR_EOF() && s != AVERROR_INVALIDDATA) throw fail("send_packet", s)
            }
        } finally {
            avcodec.av_packet_unref(pk)
        }
    }

    private fun ensureOut(frames: Int) {
        if (outCapacityFrames >= frames) return
        outPtr?.let { avutil.av_free(it) }
        val cap = maxOf(frames, 8192)
        outPtr = BytePointer(avutil.av_malloc(cap.toLong() * 2 * 4))
        outCapacityFrames = cap
        outPtrPtr.put(0, outPtr)
        if (buf.size < cap * 2) buf = FloatArray(cap * 2)
    }

    private fun convert(fr: AVFrame): Boolean {
        val inN = fr.nb_samples()
        val maxOut = swresample.swr_get_out_samples(swr, inN) + 64
        ensureOut(maxOut)
        val framePts = fr.best_effort_timestamp().let { if (it != AV_NOPTS) it else fr.pts() }
        if (nextOutFrame < 0) {
            nextOutFrame = if (framePts != AV_NOPTS) {
                val st = stream!!
                val tb = st.time_base()
                val startTime = if (st.start_time() != AV_NOPTS) st.start_time() else 0L
                Math.floorDiv((framePts - startTime) * tb.num() * OUT_RATE, tb.den().toLong())
            } else dropBefore
            // «приглушить» дрейф: если pts не дал позицию рядом с целью (битый индекс), доверяем pts
        }
        val n = swresample.swr_convert(swr, outPtrPtr, outCapacityFrames, fr.extended_data(), inN)
        if (n < 0) throw fail("swr_convert", n)
        if (n == 0) return false
        return deliver(n)
    }

    private fun flushResampler(): Boolean {
        ensureOut(4096)
        val n = swresample.swr_convert(swr, outPtrPtr, outCapacityFrames, null as PointerPointer<*>?, 0)
        if (n <= 0) return false
        return deliver(n)
    }

    /** Копирует n кадров из нативного буфера в [buf], отбрасывая то, что раньше цели перемотки. */
    private fun deliver(n: Int): Boolean {
        val start = nextOutFrame
        nextOutFrame += n
        var skip = 0
        if (start < dropBefore) {
            skip = (dropBefore - start).coerceAtMost(n.toLong()).toInt()
        }
        if (skip >= n) return false
        val count = n - skip
        FloatPointer(outPtr).position(skip.toLong() * 2).get(buf, 0, count * 2)
        frames = count
        return true
    }

    fun close() {
        aborted.set(true)
        try { packet?.let { avcodec.av_packet_free(it) } } catch (_: Throwable) {}
        try { frame?.let { avutil.av_frame_free(it) } } catch (_: Throwable) {}
        try { swr?.let { swresample.swr_free(it) } } catch (_: Throwable) {}
        try { codec?.let { avcodec.avcodec_free_context(it) } } catch (_: Throwable) {}
        try { fmt?.let { avformat.avformat_close_input(it) } } catch (_: Throwable) {}
        try {
            pb?.let {
                avutil.av_free(it.buffer())
                it.buffer(null)
                avformat.avio_context_free(it)
            }
        } catch (_: Throwable) {}
        try { outPtr?.let { avutil.av_free(it) } } catch (_: Throwable) {}
        try { outLayout?.let { avutil.av_channel_layout_uninit(it) } } catch (_: Throwable) {}
        outPtr = null; packet = null; frame = null; swr = null; codec = null; fmt = null; pb = null; stream = null
        synchronized(CallbackSlots) {
            try { readCb?.deallocate() } catch (_: Throwable) {}
            try { seekCb?.deallocate() } catch (_: Throwable) {}
        }
        readCb = null; seekCb = null
    }

    companion object {
        /** Принудительно загружает нативные библиотеки (идемпотентно). */
        fun preload() {
            avutil.av_log_set_level(avutil.AV_LOG_QUIET)
            avcodec.avcodec_version()
            avformat.avformat_version()
            swresample.swresample_version()
        }

        const val OUT_RATE = 48_000
        private const val IO_BUFFER = 64 * 1024
        private const val IO_CHUNK = 64 * 1024
        private const val AVERROR_EIO = -5
        private const val AVERROR_EXIT = -1414092869 // FFERRTAG('E','X','I','T')
        private const val AVERROR_EAGAIN = -11
        private const val AVERROR_INVALIDDATA = -1094995529 // FFERRTAG(0xF8,'I','N','D')
        private const val AVSEEK_SIZE = 0x10000
        private const val AVSEEK_FORCE = 0x20000
        private const val SEEK_SET = 0
        private const val SEEK_CUR = 1
        private const val SEEK_END = 2
        private const val AVSEEK_FLAG_BACKWARD = 1
        private const val AVFMT_FLAG_CUSTOM_IO = 0x0080
        private const val AV_NOPTS = Long.MIN_VALUE
    }
}
