package com.volna.music.desktop

import com.volna.music.desktop.log.AppLog
import java.nio.file.Files
import java.nio.file.Path

/**
 * Выбор «эффектов»: размытие и шейдерный фон нужны только при аппаратном рисовании.
 *  - Windows с видеокартой: SDK_INT = 33 (всё включено).
 *  - Программное рисование, не Windows или прошлый запуск закончился падением на старте: SDK_INT = 30 (эффекты выключены).
 * Защита от падений: перед первым кадром пишем файл render.pending и удаляем его через 8 секунд работы.
 * Если файл остался с прошлого раза, значит JVM упала в графике, и дальше эффекты отключены навсегда (render.safe).
 * Принудительно: -Dlyra.effects=on|off.
 */
object RenderMode {
    private val pending: Path get() = AppPaths.dataDir.resolve("render.pending")
    private val safe: Path get() = AppPaths.dataDir.resolve("render.safe")

    fun choose() {
        val forced = System.getProperty("lyra.effects")
        val windows = System.getProperty("os.name").orEmpty().startsWith("Windows")
        val software = System.getProperty("skiko.renderApi").equals("SOFTWARE", true)
        var crashed = false
        runCatching {
            Files.createDirectories(AppPaths.dataDir)
            if (Files.exists(pending)) { Files.deleteIfExists(pending); Files.createFile(safe); crashed = true }
        }
        val effects = when (forced) {
            "on" -> true
            "off" -> false
            else -> windows && !software && !crashed && !Files.exists(safe)
        }
        android.os.Build.VERSION.SDK_INT = if (effects) 33 else 30
        AppLog.i("Lyra", "Эффекты (размытие, шейдеры): ${if (effects) "включены" else "выключены"}${if (crashed) " — прошлый запуск упал в графике" else ""}")
        if (effects) runCatching { Files.writeString(pending, "1") }
    }

    /** Окно создано; если Skiko всё же выбрал программное рисование, выключаем эффекты до первого кадра. */
    fun onWindowReady(renderApi: String) {
        if (renderApi.equals("SOFTWARE", true) || renderApi.equals("SOFTWARE_FAST", true) || renderApi.equals("SOFTWARE_COMPAT", true)) {
            if (android.os.Build.VERSION.SDK_INT > 30) AppLog.i("Lyra", "Рисование программное ($renderApi): эффекты выключены")
            android.os.Build.VERSION.SDK_INT = 30
        }
    }

    /** Приложение проработало достаточно, графика стабильна. */
    fun markStable() { runCatching { Files.deleteIfExists(pending) } }
}
