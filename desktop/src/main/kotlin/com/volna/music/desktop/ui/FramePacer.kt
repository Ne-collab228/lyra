package com.volna.music.desktop.ui

import com.volna.music.desktop.log.AppLog
import com.volna.music.desktop.platform.waitForScreenRefresh
import org.jetbrains.skiko.SkiaLayer
import org.jetbrains.skiko.SkikoRenderDelegate
import java.awt.Container
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Ожидание обновления экрана на отдельном потоке и не дольше [capMs]: DwmFlush при погашенном экране, блокировке или
 * удалённом подключении может отвечать долго или не отвечать вовсе, а зовут его из потока интерфейса. Пока прошлое
 * ожидание не вернулось, новое не начинается (false: ждать нечем, ограничитель досыпает сам).
 */
internal class BoundedRefresh(private val flush: () -> Boolean, private val capMs: Long = 50) : () -> Boolean {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "lyra-dwm-flush").apply { isDaemon = true } }
    private var pending: Future<Boolean>? = null

    override fun invoke(): Boolean {
        if (pending?.isDone == false) return false
        val wait = worker.submit(Callable { flush() }).also { pending = it }
        return try {
            wait.get(capMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            false
        } catch (_: ExecutionException) {
            false
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }
}

/**
 * Ограничитель частоты кадров. Работает только там, где вертикальная синхронизация Skiko выключена (AMD и Direct3D,
 * см. [com.volna.music.desktop.RenderMode.configureRendering]): без неё Direct3D рисует непрерывные анимации сотни раз в секунду. Здесь кадры, идущие подряд, придерживаются до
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

    @Volatile private var warmupOver = false

    /** Прогрев закончен: выведено не меньше [freeFrames] кадров или вышло время ([finishWarmup]). */
    val warm: Boolean get() = warmupOver || frames >= freeFrames

    /** С этого момента кадры придерживаются, даже если нужное число кадров прогрева не набралось. */
    fun finishWarmup() { warmupOver = true }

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

        /** Описание видеокарты, на которой рисует окно; null, пока слой не готов. */
        fun rendererInfo(window: java.awt.Window): String? = runCatching { findLayer(window)?.renderInfo }.getOrNull()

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
                waitRefresh = BoundedRefresh(::waitForScreenRefresh),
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
