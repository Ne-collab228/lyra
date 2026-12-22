package com.volna.music.desktop

import java.io.File
import java.nio.file.Path

/** Папки приложения. Windows: %LOCALAPPDATA%\Lyra (данные, настройки, сессия) и её подпапка logs. Переопределяется `-Dlyra.dataDir=…`. */
object AppPaths {
    /**
     * Базовая папка данных. Проверочный режим (`lyra.demo`) живёт в отдельной папке `Lyra-demo`: настоящие данные пользователя
     * (сессия, очередь, статистика, профиль волны) он не читает и не пишет, а блокировка единственного экземпляра не мешает основной копии.
     */
    internal fun resolveBase(override: String?, os: String, localAppData: String?, xdgDataHome: String?, home: String, demo: Boolean): File {
        val name = if (demo) "Lyra-demo" else "Lyra"
        return when {
            !override.isNullOrBlank() -> File(override)
            os.lowercase().contains("win") -> File(localAppData ?: "$home\\AppData\\Local", name)
            else -> File(xdgDataHome ?: "$home/.local/share", name)
        }
    }

    val dataDir: Path by lazy {
        val override = System.getProperty("lyra.dataDir") ?: System.getenv("LYRA_DATA_DIR")
        val demo = System.getProperty("lyra.demo") != null
        val base = resolveBase(override, System.getProperty("os.name"), System.getenv("LOCALAPPDATA"), System.getenv("XDG_DATA_HOME"), System.getProperty("user.home"), demo)
        // демо каждый раз начинает с чистых данных
        if (demo && override.isNullOrBlank()) File(base, "files").deleteRecursively()
        base.apply { mkdirs() }.toPath()
    }
    val logsDir: File get() = File(dataDir.toFile(), "logs").apply { mkdirs() }
    val filesDir: File get() = File(dataDir.toFile(), "files").apply { mkdirs() }
    val exportsDir: File get() = File(dataDir.toFile(), "exports")
}
