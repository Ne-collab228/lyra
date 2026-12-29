package com.volna.music.desktop.clip

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.skia.Image
import java.util.concurrent.atomic.AtomicReference

/**
 * Последний кадр клипа — один на все места, где он рисуется. Картинку меняет и освобождает только поток интерфейса
 * ([post]), поэтому рисование не может попасть на освобождённую. Очереди нет: непоказанный кадр заменяется новым.
 */
class ClipSurface(private val post: (Runnable) -> Unit = { javax.swing.SwingUtilities.invokeLater(it) }) {
    /** Есть что показывать; при false слой плавно гаснет, последний кадр пока остаётся. */
    var visible by mutableStateOf(false)
        private set

    /** Клип для играющего трека ещё ищется: ни кадра, ни отказа пока не было. Развёрнутый плеер в это время не мигает. */
    var searching by mutableStateOf(false)
        private set

    /** Клип убран из-за самого окна (свёрнуто, закрыто другим, блокировка, монитор) и откроется, когда окно вернётся. */
    var away by mutableStateOf(false)
        private set

    /** Растёт с каждым [hide] контроллера (другой трек, другая обстановка): срок ожидания клипа начинается заново. */
    var round by mutableIntStateOf(0)
        private set

    /** Растёт с каждым новым кадром: читается при рисовании и перерисовывает только слой клипа. */
    var serial by mutableIntStateOf(0)
        private set

    /** Яркость клипа 0..1 за последние секунды: по ней затемнение под текстом (1 — как белый). */
    var brightness by mutableFloatStateOf(1f)
        private set

    /** Только из потока интерфейса. */
    var image: Image? = null
        private set

    @Volatile private var owner: Any? = null
    private class Frame(val source: Any, val image: Image, val brightness: Float)

    private val pending = AtomicReference<Frame?>(null)

    /** Новый источник кадров; кадры и команды прежнего больше не принимаются. */
    fun begin(source: Any) { owner = source }

    /** Картинка переходит поверхности: освободит она. */
    fun publish(source: Any, frame: Image, level: Float = 1f) {
        pending.getAndSet(Frame(source, frame, level))?.image?.close()
        post(::take)
    }

    private fun take() {
        val frame = pending.getAndSet(null) ?: return
        if (frame.source !== owner) { frame.image.close(); return }
        image?.close()
        image = frame.image
        brightness = frame.brightness
        serial++
        visible = true
        searching = false
        away = false
    }

    /**
     * Показывать сейчас нечего (в этом месте песни клипа нет, клип кончился). Кадр ещё может быть, поэтому это тоже
     * [searching]: развёрнутый плеер не мигает в паузах клипа и в конце песни.
     */
    fun hide(source: Any) = post {
        if (source === owner) {
            visible = false
            searching = true
        }
    }

    /** Клип выключен или сменился трек; [searching] — для нового трека клип ещё будут искать, [away] — см. одноимённое. */
    fun hide(searching: Boolean = false, away: Boolean = false) {
        owner = null
        post {
            this.searching = searching
            this.away = away
            round++
            if (owner == null) visible = false
        }
    }

    /** Открытый клип открывается заново: кадр ещё будет. */
    fun search() = post { searching = true }

    /** Для этого трека кадров не будет: клипа нет или он не открылся. */
    fun giveUp() = post {
        searching = false
        away = false
    }

    /**
     * Освободить кадр после затухания, если новый так и не появился. Ждущий показа кадр не трогается (на паузе он может быть
     * единственным): его заберёт уже поставленный [take].
     */
    fun release() = post {
        if (!visible) { image?.close(); image = null; serial++ }
    }
}
