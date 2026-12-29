package com.volna.music.desktop.clip

import com.volna.music.desktop.audio.EngineState
import com.volna.music.desktop.audio.EngineStatus
import com.volna.music.desktop.audio.TrackBytes
import com.volna.music.desktop.video.VideoDecoder
import com.volna.music.domain.ClipStream
import kotlinx.coroutines.CompletableDeferred
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import java.io.IOException
import java.util.concurrent.locks.LockSupport

/** Позиция слышимого звука для [trackId] с точностью до миллисекунд: движок сообщает её раз в 40 мс. */
internal class AudioClock(
    private val trackId: String,
    private val state: () -> EngineState,
    private val nanos: () -> Long = System::nanoTime,
) {
    private var seen: EngineState? = null
    private var at = 0L

    /** null — движок играет не этот трек (ещё грузится или уже следующий). */
    fun positionMs(): Long? {
        val s = state()
        if (s.trackId != trackId) return null
        if (s !== seen) { seen = s; at = nanos() }
        if (s.status != EngineStatus.PLAYING) return s.positionMs
        // между сообщениями досчитываем сами, но не дальше: при зависании звука картинка не убегает
        return s.positionMs + ((nanos() - at) / 1_000_000).coerceIn(0, 100)
    }
}

/**
 * Показ одного клипа: свой поток с пониженным приоритетом декодирует по одному кадру вперёд и отдаёт его, когда до него
 * дошёл звук. Видео следует за звуком: опоздавшие кадры пропускаются, при скачке позиции — переход по файлу.
 * Звуковые потоки этот поток ни о чём не просит и не ждёт.
 */
internal class ClipSession(
    private val stream: ClipStream,
    private val bytes: TrackBytes,
    /** Позиция трека; null — сейчас сверяться не с чем. */
    private val position: () -> Long?,
    private val surface: ClipSurface,
    private val log: (String) -> Unit,
    private val onFrame: (ptsMs: Long, clipMs: Long) -> Unit = { _, _ -> },
) : AutoCloseable {
    /** Завершается, когда клип больше не показывается из-за ошибки (значение — причина). */
    val failed = CompletableDeferred<Throwable>()

    /** Был ли показан хотя бы один кадр. */
    @Volatile var shown = false
        private set

    @Volatile private var closed = false
    @Volatile private var decoder: VideoDecoder? = null

    private val thread = Thread(::run, "lyra-clip-video").apply { isDaemon = true; priority = Thread.MIN_PRIORITY + 1 }

    fun start() {
        surface.begin(this)
        thread.start()
    }

    /** Не блокирует: поток сам освободит декодер. */
    override fun close() {
        closed = true
        decoder?.abort()
        bytes.close()
        LockSupport.unpark(thread)
    }

    /** Закрыт, и поток уже вышел. */
    val finished: Boolean get() = closed && !thread.isAlive

    fun join(timeoutMs: Long): Boolean {
        thread.join(timeoutMs)
        return !thread.isAlive
    }

    private var frames = 0
    private var skipped = 0

    private fun run() {
        val started = System.nanoTime()
        val dec = VideoDecoder(bytes)
        decoder = dec
        try {
            if (closed) return
            dec.open()
            log("клип: ${dec.codecName}, поток открыт за ${(System.nanoTime() - started) / 1_000_000} мс")
            play(dec)
        } catch (e: Throwable) {
            if (!closed) {
                log("клип: ${e.javaClass.simpleName}: ${e.message}")
                failed.complete(e)
            }
        } finally {
            decoder = null
            if (frames > 0) log("клип: показано кадров $frames, пропущено $skipped за ${(System.nanoTime() - started) / 1_000_000_000} с")
            runCatching { dec.close() }
            runCatching { bytes.close() }
        }
    }

    private fun play(dec: VideoDecoder) {
        var pending = false
        var eof = false
        var last = 0L // время последнего декодированного кадра
        var previous: Long? = null
        var seekAt = 0L
        var lagSeeks = 0
        var drawn = -1_000L // время последнего показанного кадра
        while (!closed) {
            val track = position()
            if (track == null) { rest(30); continue }
            val target = stream.clipPositionMs(track)
            if (target == null) {
                // вступление или конец песни, которых в клипе нет
                surface.hide(this)
                previous = null
                rest(60)
                continue
            }
            val jumped = previous.let { it == null || target < it - 400 || target > it + 1_500 }
            previous = target
            val now = System.nanoTime()
            val lagging = target > last + LAG_MS && now - seekAt > 4_000_000_000L && !eof
            if (jumped && (target < last - 200 || target > last + SEEK_AHEAD_MS) || lagging) {
                if (lagging && !jumped && ++lagSeeks > 3) throw IOException("Декодер не успевает за звуком")
                seekAt = now
                dec.seek(target)
                last = target
                pending = false
                eof = false
                drawn = -1_000L
                continue
            }
            if (!pending) {
                if (eof) {
                    if (target > last + 500) surface.hide(this)
                    rest(100)
                    continue
                }
                dec.skipNonReference(target - last > 500)
                pending = dec.decode()
                if (pending) last = dec.ptsMs else eof = true
                continue
            }
            val pts = dec.ptsMs
            // опоздавший кадр и лишние кадры клипов на 50–60 к/с не переводятся в картинку и не рисуются
            if (pts + dec.durationMs + LATE_MS < target || pts - drawn in 0 until MIN_GAP_MS) { pending = false; skipped++; continue }
            if (pts > target + EARLY_MS) { rest((pts - target).coerceAtMost(20)); continue }
            show(dec)
            if (frames++ == 0) log("клип: ${dec.width}×${dec.height}, первый кадр на ${pts / 1000} с")
            shown = true
            drawn = pts
            pending = false
            onFrame(pts, target)
        }
    }

    private fun show(dec: VideoDecoder) {
        val bitmap = Bitmap()
        try {
            check(bitmap.allocPixels(ImageInfo(dec.width, dec.height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE))) { "нет памяти под кадр" }
            val pixels = checkNotNull(bitmap.peekPixels())
            pixels.use { dec.copyBgra(it.addr, it.rowBytes) }
            // неизменяемая картинка делит память с bitmap, без копии
            bitmap.setImmutable()
            surface.publish(this, Image.makeFromBitmap(bitmap))
        } finally {
            bitmap.close()
        }
    }

    private fun rest(ms: Long) = LockSupport.parkNanos(this, ms.coerceAtLeast(1) * 1_000_000)

    private companion object {
        /** Чаще этого кадры не показываются (не больше 30 в секунду). */
        const val MIN_GAP_MS = 30L
        /** Кадр, опоздавший сильнее, не показывается. */
        const val LATE_MS = 40L
        /** Насколько раньше своего времени кадр отдаётся (задержка до экрана). */
        const val EARLY_MS = 10L
        /** Скачок вперёд ближе этого проще додекодировать, чем переходить по файлу. */
        const val SEEK_AHEAD_MS = 3_000L
        /** Отставание, при котором переход по файлу нужен и без скачка (кроме прочего, медленная сеть). */
        const val LAG_MS = 6_000L
    }
}
