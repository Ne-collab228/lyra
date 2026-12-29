package com.volna.music.desktop.video

import com.volna.music.desktop.audio.CallbackSlots
import com.volna.music.desktop.audio.TrackBytes
import org.bytedeco.ffmpeg.avcodec.AVCodec
import org.bytedeco.ffmpeg.avcodec.AVCodecContext
import org.bytedeco.ffmpeg.avcodec.AVPacket
import org.bytedeco.ffmpeg.avformat.AVFormatContext
import org.bytedeco.ffmpeg.avformat.AVIOContext
import org.bytedeco.ffmpeg.avformat.AVStream
import org.bytedeco.ffmpeg.avformat.Read_packet_Pointer_BytePointer_int
import org.bytedeco.ffmpeg.avformat.Seek_Pointer_long_int
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.avutil.AVFrame
import org.bytedeco.ffmpeg.global.avcodec
import org.bytedeco.ffmpeg.global.avformat
import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.ffmpeg.global.swscale
import org.bytedeco.ffmpeg.swscale.SwsContext
import org.bytedeco.javacpp.BytePointer
import org.bytedeco.javacpp.DoublePointer
import org.bytedeco.javacpp.IntPointer
import org.bytedeco.javacpp.Pointer
import org.bytedeco.javacpp.PointerPointer
import java.io.IOException

/**
 * Декодер видеодорожки клипа: [TrackBytes] -> FFmpeg (AVIO с произвольным доступом) -> кадр, который по запросу
 * переводится в BGRA прямо в память вызывающего ([copyBgra]). Не больше [MAX_LONG]×[MAX_SHORT]: крупнее — уменьшается.
 * Декодирует в вызывающем потоке (своих потоков у кодека нет), поэтому приоритет потока действует на всю работу.
 * Не потокобезопасен: все вызовы делает один поток; [abort] можно вызвать из любого.
 */
class VideoDecoder(private val bytes: TrackBytes) : AutoCloseable {
    @Volatile private var aborted = false

    private var fmt: AVFormatContext? = null
    private var pb: AVIOContext? = null
    private var codec: AVCodecContext? = null
    private var sws: SwsContext? = null
    private var packet: AVPacket? = null
    private var frame: AVFrame? = null
    private var stream: AVStream? = null
    private var streamIndex = -1
    private var readCb: Read_packet_Pointer_BytePointer_int? = null
    private var seekCb: Seek_Pointer_long_int? = null
    private val dstData = PointerPointer<Pointer>(4)
    private val dstStride = IntPointer(4L)

    private val ioBuf = ByteArray(IO_CHUNK)
    private var ioPos = 0L
    @Volatile private var ioError: IOException? = null
    private var sourceEof = false
    private var defaultDurationMs = 40L
    private var swsKey = ""
    private var lumaRow = ByteArray(0)

    var codecName: String? = null; private set

    /** Размер кадра на выходе; известен после первого успешного [decode]. */
    var width = 0; private set
    var height = 0; private set

    /** Время декодированного кадра от начала видео и его длительность. */
    var ptsMs = 0L; private set
    var durationMs = 40L; private set

    fun abort() { aborted = true }

    @Throws(IOException::class)
    fun open() {
        avutil.av_log_set_level(avutil.AV_LOG_QUIET)
        val read = synchronized(CallbackSlots) {
            object : Read_packet_Pointer_BytePointer_int() {
                override fun call(opaque: Pointer?, buf: BytePointer?, bufSize: Int): Int {
                    if (aborted) return AVERROR_EXIT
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
                override fun call(opaque: Pointer?, offset: Long, whence: Int): Long = when (whence and AVSEEK_FORCE.inv()) {
                    AVSEEK_SIZE -> bytes.length ?: -1L
                    SEEK_SET -> { ioPos = offset; offset }
                    SEEK_CUR -> { ioPos += offset; ioPos }
                    SEEK_END -> bytes.length?.let { ioPos = it + offset; ioPos } ?: -1L
                    else -> -1L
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
            val opts = AVDictionary(null)
            avutil.av_dict_set(opts, "probesize", "131072", 0)
            avutil.av_dict_set(opts, "analyzeduration", "200000", 0)
            var r = avformat.avformat_open_input(ctx, null as String?, null, opts)
            avutil.av_dict_free(opts)
            if (r < 0) { fmt = null; throw fail("open_input", r) } // при ошибке ctx уже освобождён
            r = avformat.avformat_find_stream_info(ctx, null as AVDictionary?)
            if (r < 0) throw fail("find_stream_info", r)
            val idx = avformat.av_find_best_stream(ctx, avutil.AVMEDIA_TYPE_VIDEO, -1, -1, null as AVCodec?, 0)
            if (idx < 0) throw IOException("В файле нет видеопотока")
            streamIndex = idx
            val st = ctx.streams(idx)
            stream = st
            // звук и прочие дорожки не читаем
            for (i in 0 until ctx.nb_streams()) if (i != idx) ctx.streams(i).discard(avcodec.AVDISCARD_ALL)
            val par = st.codecpar()
            val dec = avcodec.avcodec_find_decoder(par.codec_id()) ?: throw IOException("Нет декодера для кодека ${par.codec_id()}")
            val cc = avcodec.avcodec_alloc_context3(dec) ?: throw IOException("avcodec_alloc_context3 failed")
            codec = cc
            r = avcodec.avcodec_parameters_to_context(cc, par)
            if (r < 0) throw fail("parameters_to_context", r)
            // один поток: декодер не занимает соседние ядра в обход пониженного приоритета и не задерживает кадры
            cc.thread_count(1)
            r = avcodec.avcodec_open2(cc, dec, null as AVDictionary?)
            if (r < 0) throw fail("avcodec_open2", r)
            codecName = avcodec.avcodec_get_name(par.codec_id())?.string
            packet = avcodec.av_packet_alloc()
            frame = avutil.av_frame_alloc()
            val rate = st.avg_frame_rate()
            if (rate.num() > 0 && rate.den() > 0) defaultDurationMs = (1000L * rate.den() / rate.num()).coerceIn(1, 1000)
        } catch (e: Throwable) {
            close()
            throw e as? IOException ?: IOException(e.message ?: e.javaClass.simpleName, e)
        }
    }

    private fun fail(what: String, code: Int): IOException {
        ioError?.let { return it }
        if (aborted) return IOException("Прервано")
        val b = ByteArray(128)
        avutil.av_strerror(code, b, b.size.toLong())
        return IOException("FFmpeg $what: ${String(b).trimEnd('\u0000')} ($code)")
    }

    /** Переход к ключевому кадру не позже [ms]; кадры до нужного места вызывающий пропускает сам. */
    @Throws(IOException::class)
    fun seek(ms: Long) {
        val st = stream ?: throw IOException("closed")
        val tb = st.time_base()
        val ts = startTime(st) + Math.floorDiv(ms * tb.den(), 1000L * tb.num())
        val r = avformat.av_seek_frame(fmt, streamIndex, ts, AVSEEK_FLAG_BACKWARD)
        if (r < 0) throw fail("seek", r)
        avcodec.avcodec_flush_buffers(codec)
        sourceEof = false
        ptsMs = ms
    }

    /** Пока отстаём: не декодировать кадры, на которые не ссылаются другие. */
    fun skipNonReference(on: Boolean) {
        codec?.skip_frame(if (on) avcodec.AVDISCARD_NONREF else avcodec.AVDISCARD_DEFAULT)
    }

    /** Декодирует следующий кадр. false = конец видео. */
    @Throws(IOException::class)
    fun decode(): Boolean {
        while (true) {
            if (aborted) throw IOException("Прервано")
            val fr = frame ?: throw IOException("closed")
            val r = avcodec.avcodec_receive_frame(codec, fr)
            if (r == 0) {
                take(fr)
                return true
            }
            if (r == avutil.AVERROR_EOF()) return false
            if (r == AVERROR_INVALIDDATA) continue
            if (r != AVERROR_EAGAIN) throw fail("receive_frame", r)
            feed()
        }
    }

    private fun startTime(st: AVStream) = if (st.start_time() != AV_NOPTS) st.start_time() else 0L

    private fun take(fr: AVFrame) {
        val st = stream!!
        val tb = st.time_base()
        val ts = fr.best_effort_timestamp().let { if (it != AV_NOPTS) it else fr.pts() }
        ptsMs = if (ts != AV_NOPTS) Math.floorDiv((ts - startTime(st)) * tb.num() * 1000L, tb.den().toLong()) else ptsMs + durationMs
        val d = fr.duration()
        durationMs = if (d > 0) (d * tb.num() * 1000L / tb.den()).coerceIn(1, 10_000) else defaultDurationMs
        val w = fr.width()
        val h = fr.height()
        val scale = minOf(1.0, MAX_LONG.toDouble() / maxOf(w, h), MAX_SHORT.toDouble() / minOf(w, h))
        width = if (scale < 1.0) (w * scale).toInt() and 1.inv() else w
        height = if (scale < 1.0) (h * scale).toInt() and 1.inv() else h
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
                ioError?.let { throw it }
                sourceEof = true
                avcodec.avcodec_send_packet(codec, null as AVPacket?)
                return
            }
            throw fail("read_frame", r)
        }
        try {
            // обрыв сети демультиплексор может принять за конец фрагмента: ошибку чтения не теряем
            ioError?.let { throw it }
            if (pk.stream_index() == streamIndex) {
                val s = avcodec.avcodec_send_packet(codec, pk)
                if (s < 0 && s != AVERROR_EAGAIN && s != avutil.AVERROR_EOF() && s != AVERROR_INVALIDDATA) throw fail("send_packet", s)
            }
        } finally {
            avcodec.av_packet_unref(pk)
        }
    }

    /**
     * Яркость светлых мест декодированного кадра, 0..1: по редкой сетке Y-плоскости берётся среднее в 8×6 клетках, ответ —
     * пятая по яркости клетка (не меньше среднего по кадру). Мелкий блик не считается, светлая область — считается.
     * Незнакомый формат (10 бит) — 1, как белый кадр.
     */
    fun brightness(): Float {
        val fr = frame ?: return 1f
        val format = fr.format()
        val eightBit = format == avutil.AV_PIX_FMT_YUV420P || format == avutil.AV_PIX_FMT_YUVJ420P || format == avutil.AV_PIX_FMT_NV12 ||
            format == avutil.AV_PIX_FMT_YUV422P || format == avutil.AV_PIX_FMT_YUV444P || format == avutil.AV_PIX_FMT_GRAY8
        val w = fr.width()
        val h = fr.height()
        val stride = fr.linesize(0)
        if (!eightBit || w < GRID_X || h < GRID_Y || stride < w) return 1f
        if (lumaRow.size < w) lumaRow = ByteArray(w)
        val plane = fr.data(0)
        val cells = IntArray(CELLS_X * CELLS_Y)
        for (y in 0 until GRID_Y) {
            plane.position((2L * y + 1) * h / (2 * GRID_Y) * stride).get(lumaRow, 0, w)
            for (x in 0 until GRID_X) {
                val cell = y * CELLS_Y / GRID_Y * CELLS_X + x * CELLS_X / GRID_X
                cells[cell] += lumaRow[((2 * x + 1) * w / (2 * GRID_X))].toInt() and 0xff
            }
        }
        plane.position(0)
        val perCell = GRID_X / CELLS_X * (GRID_Y / CELLS_Y)
        val full = fr.color_range() == avutil.AVCOL_RANGE_JPEG || format == avutil.AV_PIX_FMT_YUVJ420P
        fun level(sum: Float) = (if (full) sum / 255f else (sum - 16f) / 219f).coerceIn(0f, 1f)
        val mean = cells.sum().toFloat() / (perCell * cells.size)
        cells.sort()
        return level(maxOf(mean, cells[cells.size - 5].toFloat() / perCell))
    }

    /** Переводит декодированный кадр в BGRA ([width]×[height]) по адресу [address] со строками по [rowBytes] байт. */
    @Throws(IOException::class)
    fun copyBgra(address: Long, rowBytes: Int) {
        val fr = frame ?: throw IOException("closed")
        val space = when (fr.colorspace()) {
            avutil.AVCOL_SPC_BT709 -> swscale.SWS_CS_ITU709
            avutil.AVCOL_SPC_BT470BG, avutil.AVCOL_SPC_SMPTE170M -> swscale.SWS_CS_ITU601
            else -> if (minOf(fr.width(), fr.height()) >= 720) swscale.SWS_CS_ITU709 else swscale.SWS_CS_ITU601
        }
        val fullRange = if (fr.color_range() == avutil.AVCOL_RANGE_JPEG) 1 else 0
        val key = "${fr.width()}x${fr.height()}:${fr.format()}>${width}x$height:$space:$fullRange"
        if (key != swsKey) {
            sws?.let { swscale.sws_freeContext(it) }
            val ctx = swscale.sws_getContext(
                fr.width(), fr.height(), fr.format(), width, height, avutil.AV_PIX_FMT_BGRA,
                swscale.SWS_BILINEAR, null, null, null as DoublePointer?,
            ) ?: throw IOException("sws_getContext failed")
            sws = ctx
            val table = swscale.sws_getCoefficients(space)
            swscale.sws_setColorspaceDetails(ctx, table, fullRange, swscale.sws_getCoefficients(swscale.SWS_CS_DEFAULT), 1, 0, 1 shl 16, 1 shl 16)
            swsKey = key
        }
        val target = Address(address)
        dstData.put(0L, target)
        for (i in 1..3) dstData.put(i.toLong(), null as Pointer?)
        dstStride.put(0L, rowBytes)
        for (i in 1..3) dstStride.put(i.toLong(), 0)
        val r = swscale.sws_scale(sws, fr.data(), fr.linesize(), 0, fr.height(), dstData, dstStride)
        if (r <= 0) throw fail("sws_scale", r)
    }

    override fun close() {
        aborted = true
        try { packet?.let { avcodec.av_packet_free(it) } } catch (_: Throwable) {}
        try { frame?.let { avutil.av_frame_free(it) } } catch (_: Throwable) {}
        try { sws?.let { swscale.sws_freeContext(it) } } catch (_: Throwable) {}
        try { codec?.let { avcodec.avcodec_free_context(it) } } catch (_: Throwable) {}
        try { fmt?.let { avformat.avformat_close_input(it) } } catch (_: Throwable) {}
        try {
            pb?.let {
                avutil.av_free(it.buffer())
                it.buffer(null)
                avformat.avio_context_free(it)
            }
        } catch (_: Throwable) {}
        packet = null; frame = null; sws = null; codec = null; fmt = null; pb = null; stream = null; swsKey = ""
        synchronized(CallbackSlots) {
            try { readCb?.deallocate() } catch (_: Throwable) {}
            try { seekCb?.deallocate() } catch (_: Throwable) {}
        }
        readCb = null; seekCb = null
    }

    /** Указатель на чужую память (пиксели картинки Skia): ничего не освобождает. */
    private class Address(value: Long) : Pointer() {
        init { address = value }
    }

    private companion object {
        const val MAX_LONG = 1280
        const val MAX_SHORT = 720
        /** Сетка замера яркости: 32×18 точек, по 4×3 в каждой из 8×6 клеток. */
        const val GRID_X = 32
        const val GRID_Y = 18
        const val CELLS_X = 8
        const val CELLS_Y = 6
        const val IO_BUFFER = 64 * 1024
        const val IO_CHUNK = 64 * 1024
        const val AVERROR_EIO = -5
        const val AVERROR_EXIT = -1414092869 // FFERRTAG('E','X','I','T')
        const val AVERROR_EAGAIN = -11
        const val AVERROR_INVALIDDATA = -1094995529 // FFERRTAG(0xF8,'I','N','D')
        const val AVSEEK_SIZE = 0x10000
        const val AVSEEK_FORCE = 0x20000
        const val SEEK_SET = 0
        const val SEEK_CUR = 1
        const val SEEK_END = 2
        const val AVSEEK_FLAG_BACKWARD = 1
        const val AVFMT_FLAG_CUSTOM_IO = 0x0080
        const val AV_NOPTS = Long.MIN_VALUE
    }
}
