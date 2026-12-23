package com.volna.music.desktop.ui

import com.volna.music.desktop.log.AppLog
import com.volna.music.desktop.platform.waitForScreenRefresh
import org.jetbrains.skiko.SkiaLayer
import org.jetbrains.skiko.SkikoRenderDelegate
import java.awt.Container

/**
 * Ограничитель частоты кадров. Вертикальная синхронизация Skiko выключена (см. [com.volna.music.desktop.RenderMode.configureRendering]),
 * а без неё Direct3D рисует непрерывные анимации сотни раз в секунду. Здесь кадры, идущие подряд, придерживаются до
 * следующего обновления экрана (не чаще [intervalNanos]); редкие кадры не задерживаются вовсе.
 * Первые [freeFrames] кадров не придерживаются: это прогрев (см. [WARMUP_FRAMES]).
 */
internal class FramePacer(
    private val intervalNanos: () -> Long,
    private val waitRefresh: () -> Boolean,
    private val now: () -> Long = System::nanoTime,
    private val sleep: (Long) -> Unit = ::preciseSleep,
    private val freeFrames: Int = 0,
) {
    private var last = 0L

    /** Сколько кадров нарисовано через ограничитель (читается из потока интерфейса). */
    @Volatile var frames = 0
        private set

    /** Прогрев закончен: выведено не меньше [freeFrames] кадров. */
    val warm: Boolean get() = frames >= freeFrames

    /** Вызывать перед рисованием кадра. Возвращает, сколько наносекунд подождали. */
    fun beforeFrame(): Long {
        val arrived = now()
        val interval = intervalNanos()
        if (warm && frames > 0 && arrived - last < interval) {
            waitRefresh()
            // ждать нечем или обновление экрана чаще заданного предела: досыпаем остаток (с допуском на неточность таймера)
            val since = now() - last
            if (since < interval - interval / 8) sleep(interval - since)
        }
        last = now()
        frames++
        return last - arrived
    }

    private class Paced(private val inner: SkikoRenderDelegate, val pacer: FramePacer) : SkikoRenderDelegate {
        override fun onRender(canvas: org.jetbrains.skia.Canvas, width: Int, height: Int, nanoTime: Long) {
            val waited = pacer.beforeFrame()
            inner.onRender(canvas, width, height, nanoTime + waited)
        }
    }

    companion object {
        /** Наибольшая частота кадров на «слабом» компьютере: выше экрана всё равно не будет. */
        const val MAX_FPS_LOW_POWER = 60

        /**
         * Прогрев Direct3D: пока окно не вывело несколько сотен кадров после запуска, поток видеодрайвера AMD занимает
         * ядро процессора целиком, даже если интерфейс стоит на месте. Без ограничителя и без вертикальной синхронизации
         * такое число кадров выводится за пару секунд.
         */
        const val WARMUP_FRAMES = 600

        fun interval(refreshHz: Int, maxFps: Int): Long =
            1_000_000_000L / (if (refreshHz in 24..500) refreshHz else 60).coerceAtMost(maxFps)

        private fun preciseSleep(nanos: Long) {
            var ms = nanos / 1_000_000
            if (ms % 10 == 0L) ms-- // Java повышает точность таймера Windows только для пауз, не кратных 10 мс
            if (ms > 0) try { Thread.sleep(ms) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        }

        /** Подключает ограничитель к окну Compose. null — слой рисования не найден. */
        fun install(window: java.awt.Window, lowPower: () -> Boolean): FramePacer? {
            val layer = findLayer(window)
            val inner = layer?.renderDelegate
            if (layer == null || inner == null) {
                AppLog.w("Lyra", "Ограничитель кадров не подключён: слой рисования не найден")
                return null
            }
            if (inner is Paced) return inner.pacer
            var hz = 60
            var hzAt = 0L
            val pacer = FramePacer(
                intervalNanos = {
                    // частота экрана меняется редко (другой монитор, питание от батареи): спрашиваем не на каждый кадр
                    val t = System.nanoTime()
                    if (hzAt == 0L || t - hzAt > 2_000_000_000L) {
                        hz = runCatching { window.graphicsConfiguration.device.displayMode.refreshRate }.getOrDefault(60)
                        hzAt = t
                    }
                    interval(hz, if (lowPower()) MAX_FPS_LOW_POWER else 500)
                },
                waitRefresh = ::waitForScreenRefresh,
                freeFrames = if (window.isDirect3d()) System.getProperty("lyra.warmupFrames")?.toIntOrNull() ?: WARMUP_FRAMES else 0,
            )
            layer.renderDelegate = Paced(inner, pacer)
            return pacer
        }

        private fun java.awt.Window.isDirect3d(): Boolean =
            runCatching { (this as androidx.compose.ui.awt.ComposeWindow).renderApi.name }.getOrNull() == "DIRECT3D"

        private fun findLayer(c: Container): SkiaLayer? {
            for (child in c.components) {
                if (child is SkiaLayer) return child
                if (child is Container) findLayer(child)?.let { return it }
            }
            return null
        }
    }
}
