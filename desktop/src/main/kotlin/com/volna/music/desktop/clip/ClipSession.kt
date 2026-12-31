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
    stream: ClipStream,
    private val bytes: TrackBytes,
    /** Позиция трека; null — сейчас сверяться не с чем. */
    private val position: () -> Long?,
    private val surface: ClipSurface,
    /** Первый кадр отдан на экран; значение — «1280×720 h264» для журнала. */
    private val onShown: (String) -> Unit = {},
    private val onFrame: (ptsMs: Long, clipMs: Long) -> Unit = { _, _ -> },
) : AutoCloseable {
    @Volatile private var timing = stream

    /** Уточнённая карта времени того же файла: картинка переходит на неё с того же кадра на экране, не гаснет. */
    fun retime(timed: ClipStream) {
        timing = timed
        LockSupport.unpark(thread)
    }

    /** Завершается, когда клип больше не показывается из-за ошибки (значение — причина). */
    val failed = CompletableDeferred<Throwable>()

    /** Был ли отдан хотя бы один кадр. */
    @Volatile var shown = false
        private set

    private enum class Stage { OPENING, NO_AUDIO, NO_PLACE, ENDED, CATCHING_UP, WAITING_FRAME, DECODING }

    @Volatile private var stage = Stage.OPENING
    @Volatile private var framePts = 0L
    @Volatile private var clipTime = 0L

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

    /** Почему кадра всё ещё нет, словами для журнала. */
    fun describe(): String = when (stage) {
        Stage.OPENING -> "видео ещё загружается"
        Stage.NO_AUDIO -> "ждём звук этого трека"
        Stage.NO_PLACE -> "в этом месте песни клипа нет"
        Stage.ENDED -> "видео кончилось раньше этого места"
        Stage.CATCHING_UP -> "догоняем звук (кадр ${framePts / 1000} с, нужен ${clipTime / 1000} с)"
        Stage.WAITING_FRAME -> "кадр впереди звука (кадр ${framePts / 1000} с, звук ${clipTime / 1000} с)"
        Stage.DECODING -> "декодируется"
    }

    private val brightness = BrightnessWindow()

    private fun run() {
        var dec: VideoDecoder? = null
        try {
            // конструктор тоже здесь: на нём впервые грузятся нативные библиотеки
            dec = VideoDecoder(bytes)
            decoder = dec
            if (closed) return
            dec.open()
            stage = Stage.DECODING
            play(dec)
        } catch (e: Throwable) {
            if (!closed) failed.complete(e)
        } finally {
            decoder = null
            runCatching { dec?.close() }
            runCatching { bytes.close() }
            // поток не может закончиться молча: контроллер ждёт либо закрытия, либо причины
            if (!closed) failed.complete(IllegalStateException("поток клипа завершился"))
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
            if (track == null) { stage = Stage.NO_AUDIO; rest(30); continue }
            val target = timing.clipPositionMs(track)
            if (target == null) {
                stage = Stage.NO_PLACE
                // вступление или конец песни, которых в клипе нет
                surface.hide(this)
                previous = null
                rest(60)
                continue
            }
            val jumped = previous.let { it == null || target < it - 400 || target > it + 1_500 }
            previous = target
            clipTime = target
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
                    stage = Stage.ENDED
                    if (target > last + 500) surface.hide(this)
                    rest(100)
                    continue
                }
                dec.skipNonReference(target - last > 500)
                pending = dec.decode()
                if (pending) { last = dec.ptsMs; framePts = last } else eof = true
                continue
            }
            val pts = dec.ptsMs
            // опоздавший кадр и лишние кадры клипов на 50–60 к/с не переводятся в картинку и не рисуются
            if (pts + dec.durationMs + LATE_MS < target || pts - drawn in 0 until MIN_GAP_MS) { stage = Stage.CATCHING_UP; pending = false; continue }
            if (pts > target + EARLY_MS) { stage = Stage.WAITING_FRAME; rest((pts - target).coerceAtMost(20)); continue }
            stage = Stage.DECODING
            show(dec)
            if (!shown) { shown = true; onShown("${dec.width}×${dec.height} ${dec.codecName}") }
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
            surface.publish(this, Image.makeFromBitmap(bitmap), brightness.add(dec.ptsMs, dec.brightness()))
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
