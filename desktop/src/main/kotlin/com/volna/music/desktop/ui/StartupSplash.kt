package com.volna.music.desktop.ui

import com.volna.music.desktop.StartupTrace
import com.volna.music.desktop.log.AppLog
import com.volna.music.desktop.platform.setTitleBarTheme
import java.awt.Canvas
import java.awt.Color
import java.awt.Dimension
import java.awt.EventQueue
import java.awt.Frame
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GraphicsEnvironment
import java.awt.Image
import java.awt.MediaTracker
import java.awt.RenderingHints
import java.awt.Toolkit
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.io.File

/** Цвета заставки: те, что были у окна в прошлый раз (настройки темы читаются позже, чем нужна заставка). */
internal data class SplashColors(val dark: Boolean, val background: Int) {
    companion object {
        /** Первый запуск: тема «Чёрная», как у приложения по умолчанию. */
        val DEFAULT = SplashColors(true, 0xFF000000.toInt())

        fun load(file: File): SplashColors = runCatching {
            val (dark, background) = file.readText().trim().split(' ')
            SplashColors(dark == "dark", background.toLong(16).toInt())
        }.getOrDefault(DEFAULT)

        /** Пишет файл, только если цвета изменились. */
        fun save(file: File, colors: SplashColors) {
            if (file.isFile && load(file) == colors) return
            runCatching {
                file.parentFile?.mkdirs()
                file.writeText((if (colors.dark) "dark " else "light ") + Integer.toHexString(colors.background))
            }
        }
    }
}

/**
 * Окно с логотипом на месте будущего окна Lyra, пока собирается интерфейс: появляется сразу после щелчка по ярлыку.
 * Чистый AWT, без Compose, Skia и Swing: Swing читает при старте оформление Windows, и это бывает добрых полсекунды.
 * Размер, положение и цвет — как у настоящего окна. Настоящее окно открывается под заставкой, а она убирается после
 * первого нарисованного кадра. Ошибка здесь не мешает запуску: без заставки всё работает как раньше.
 */
object StartupSplash {
    private const val LOGO_SIZE = 128
    /** Страховка: заставка не должна остаться поверх окна, если первый кадр почему-то не нарисован. */
    private const val MAX_SHOWN_MS = 30_000L

    @Volatile private var frame: Frame? = null // меняется только в потоке интерфейса
    @Volatile private var dismissed = false

    /**
     * Показать заставку и дождаться, пока она нарисуется: параллельно с остальным запуском было медленнее (потоки ждали
     * друг друга на загрузке нативных библиотек). [onClose] — пользователь закрыл её крестиком, не дождавшись запуска.
     */
    fun show(colorsFile: File, onClose: () -> Unit) {
        if (GraphicsEnvironment.isHeadless()) return
        runCatching { EventQueue.invokeAndWait { create(SplashColors.load(colorsFile), onClose) } }
            .onFailure { AppLog.w("Lyra", "Заставка не показана: ${(it.cause ?: it).javaClass.simpleName}") }
    }

    private fun create(colors: SplashColors, onClose: () -> Unit) {
        val color = Color(colors.background, false)
        val logo: Image? = Thread.currentThread().contextClassLoader.getResourceAsStream("icons/lyra-splash.png")
            ?.use { Toolkit.getDefaultToolkit().createImage(it.readBytes()) }
        val canvas = object : Canvas() {
            override fun paint(g: Graphics) {
                val g2 = g.create() as Graphics2D
                g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
                if (logo != null) g2.drawImage(logo, (width - LOGO_SIZE) / 2, (height - LOGO_SIZE) / 2, LOGO_SIZE, LOGO_SIZE, this)
                g2.dispose()
            }
        }
        if (logo != null) MediaTracker(canvas).apply { addImage(logo, 0); waitForID(0, 2_000) }
        val window = Frame("Lyra")
        // цвет задаётся до показа: иначе окно на мгновение белое
        window.background = color
        canvas.background = color
        window.add(canvas)
        if (logo != null) window.iconImage = logo
        window.addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent) = onClose()
        })
        val prefs = WindowPrefs.load()
        window.minimumSize = Dimension(WindowPrefs.MIN_WIDTH, WindowPrefs.MIN_HEIGHT)
        window.setSize(prefs.width.coerceAtLeast(WindowPrefs.MIN_WIDTH), prefs.height.coerceAtLeast(WindowPrefs.MIN_HEIGHT))
        val position = prefs.savedPosition()
        if (position != null) window.location = position else window.setLocationRelativeTo(null)
        window.addNotify() // заголовку в цвет темы нужно уже созданное окно
        setTitleBarTheme(window, colors.dark, colors.background)
        if (prefs.maximized) window.extendedState = Frame.MAXIMIZED_BOTH
        frame = window
        window.isVisible = true
        canvas.graphics?.let { canvas.paint(it); it.dispose() }
        Toolkit.getDefaultToolkit().sync()
        StartupTrace.mark("заставка")
        Thread({
            runCatching { Thread.sleep(MAX_SHOWN_MS) }
            dismiss()
        }, "lyra-splash-timeout").apply { isDaemon = true }.start()
    }

    /** Настоящее окно вот-вот покажется: до его первого кадра заставка остаётся сверху, иначе мелькнул бы пустой цвет. */
    fun coverRealWindow() {
        frame?.isAlwaysOnTop = true
    }

    /** Повторный щелчок по ярлыку во время запуска. */
    fun toFront() {
        EventQueue.invokeLater {
            frame?.let { it.extendedState = it.extendedState and Frame.ICONIFIED.inv(); it.toFront(); it.requestFocus() }
        }
    }

    /** Убрать заставку (настоящее окно нарисовано или не будет показано). Можно звать из любого потока и не раз. */
    fun dismiss() {
        if (dismissed) return
        dismissed = true
        EventQueue.invokeLater {
            frame?.dispose()
            frame = null
        }
    }
}
