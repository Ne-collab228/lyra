package com.volna.music.desktop.di

import android.content.Context
import com.volna.music.desktop.data.SafeFiles
import com.volna.music.desktop.log.AppLog
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Настройки только для desktop (громкость, нормализация, устройство вывода). Один JSON-файл `desktop-prefs.json`
 * в папке данных: запись атомарная и отложенная, повреждённый файл откладывается в сторону. Экземпляры на один и тот же
 * файл разделяют состояние, поэтому `DesktopPrefs(context)` можно создавать где угодно.
 */
class DesktopPrefs(context: Context) {
    private val store = Store.forFile(File(context.filesDir, "desktop-prefs.json"))

    var normalize: Boolean
        get() = store.data.normalize
        set(v) = store.update { it.copy(normalize = v) }
    var output: String?
        get() = store.data.output
        set(v) = store.update { it.copy(output = v) }
    var volumePercent: Int
        get() = store.data.volume
        set(v) = store.update { it.copy(volume = v.coerceIn(0, 100)) }

    var closeToTray: Boolean
        get() = store.data.closeToTray
        set(v) = store.update { it.copy(closeToTray = v) }

    /** «Меньше нагрузки на компьютер»: auto, on или off (см. LowPowerMode). */
    var lowPower: String
        get() = store.data.lowPower
        set(v) = store.update { it.copy(lowPower = v) }

    /** «Управление из Minecraft»: локальная связь с модом (см. пакет remote). */
    var minecraftRemote: Boolean
        get() = store.data.minecraftRemote
        set(v) = store.update { it.copy(minecraftRemote = v) }

    /** «Клип на фоне»: видео без звука вместо цветного фона. */
    var clipBackground: Boolean
        get() = store.data.clipBackground
        set(v) = store.update { it.copy(clipBackground = v) }

    fun flush() = store.flush()

    @Serializable
    internal data class Data(val normalize: Boolean = true, val output: String? = null, val volume: Int = 100, val closeToTray: Boolean = false, val lowPower: String = "auto", val minecraftRemote: Boolean = true, val clipBackground: Boolean = true)

    internal class Store private constructor(private val file: File, private val log: (String) -> Unit, private val delayMs: Long) {
        @Volatile var data: Data = SafeFiles.readParsed(file, log) { Json { ignoreUnknownKeys = true }.decodeFromString(Data.serializer(), it) } ?: Data()
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        private var dirty = false
        private var scheduled: ScheduledFuture<*>? = null

        @Synchronized fun update(f: (Data) -> Data) {
            data = f(data); dirty = true
            if (scheduled?.isDone != false) scheduled = writer.schedule({ flush() }, delayMs, TimeUnit.MILLISECONDS)
        }

        @Synchronized fun flush() {
            if (!dirty) return
            dirty = false
            try { SafeFiles.writeAtomic(file, json.encodeToString(Data.serializer(), data)) }
            catch (e: Exception) { dirty = true; log("настройки: не удалось записать файл (${e.javaClass.simpleName})") }
        }

        companion object {
            private val all = ConcurrentHashMap<String, Store>()
            private val writer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "lyra-prefs-writer").apply { isDaemon = true } }
            fun forFile(file: File, log: (String) -> Unit = AppLog.logger, delayMs: Long = 300L): Store =
                all.getOrPut(file.absolutePath) { Store(file, log, delayMs) }
            fun flushAll() = all.values.forEach { it.flush() }
            /** Для тестов: забыть кэш экземпляров. */
            fun reset() = all.clear()
        }
    }

    companion object {
        fun flushAll() = Store.flushAll()
        internal fun resetForTests() = Store.reset()
    }
}
