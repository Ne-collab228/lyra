package com.volna.music.desktop.clip

import androidx.compose.runtime.getValue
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

    /** Растёт с каждым новым кадром: читается при рисовании и перерисовывает только слой клипа. */
    var serial by mutableIntStateOf(0)
        private set

    /** Только из потока интерфейса. */
    var image: Image? = null
        private set

    @Volatile private var owner: Any? = null
    private val pending = AtomicReference<Pair<Any, Image>?>(null)

    /** Новый источник кадров; кадры и команды прежнего больше не принимаются. */
    fun begin(source: Any) { owner = source }

    /** Картинка переходит поверхности: освободит она. */
    fun publish(source: Any, frame: Image) {
        pending.getAndSet(source to frame)?.second?.close()
        post(::take)
    }

    private fun take() {
        val (source, frame) = pending.getAndSet(null) ?: return
        if (source !== owner) { frame.close(); return }
        image?.close()
        image = frame
        serial++
        visible = true
    }

    /** Показывать сейчас нечего (в этом месте песни клипа нет). */
    fun hide(source: Any) = post { if (source === owner) visible = false }

    /** Клип выключен или сменился трек. */
    fun hide() {
        owner = null
        post { if (owner == null) visible = false }
    }

    /** Освободить кадр после затухания, если новый так и не появился. */
    fun release() = post {
        pending.getAndSet(null)?.second?.close()
        if (!visible) { image?.close(); image = null; serial++ }
    }
}
