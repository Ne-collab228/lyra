package com.volna.music.desktop

import java.io.File
import java.nio.file.Path

/** Папки приложения. Windows: %LOCALAPPDATA%\Lyra (данные, настройки, сессия) и её подпапка logs. Переопределяется `-Dlyra.dataDir=…`. */
object AppPaths {
    val dataDir: Path by lazy {
        val override = System.getProperty("lyra.dataDir") ?: System.getenv("LYRA_DATA_DIR")
        val base: File = when {
            !override.isNullOrBlank() -> File(override)
            System.getProperty("os.name").lowercase().contains("win") ->
                File(System.getenv("LOCALAPPDATA") ?: (System.getProperty("user.home") + "\\AppData\\Local"), "Lyra")
            else -> File(System.getenv("XDG_DATA_HOME") ?: (System.getProperty("user.home") + "/.local/share"), "Lyra")
        }
        base.apply { mkdirs() }.toPath()
    }
    val logsDir: File get() = File(dataDir.toFile(), "logs").apply { mkdirs() }
    val filesDir: File get() = File(dataDir.toFile(), "files").apply { mkdirs() }
    val exportsDir: File get() = File(dataDir.toFile(), "exports")
}
