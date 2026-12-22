package com.volna.music.desktop

import com.volna.music.desktop.log.AppLog
import java.nio.file.Files
import java.nio.file.Path

/**
 * Выбор «эффектов»: размытие и шейдерный фон нужны только при аппаратном рисовании.
 *  - Windows с видеокартой: SDK_INT = 33 (всё включено).
 *  - Программное рисование, не Windows или прошлый запуск закончился падением на старте: SDK_INT = 30 (эффекты выключены).
 * Защита от падений: перед первым кадром пишем файл render.pending и удаляем его через 8 секунд работы.
 * Если файл остался с прошлого раза, значит JVM упала в графике, и эффекты отключаются (render.safe, внутри версия приложения).
 * Обычный выход (даже в первые секунды) файл render.pending убирает. Безопасный режим повторно пробуется после обновления
 * приложения и по кнопке в настройках.
 * Принудительно: -Dlyra.effects=on|off.
 */
object RenderMode {
    private val pending: Path get() = AppPaths.dataDir.resolve("render.pending")
    private val safe: Path get() = AppPaths.dataDir.resolve("render.safe")
    private val VERSION: String get() = com.volna.music.BuildConfig.VERSION_NAME

    /** Эффекты выключены из-за сбоя графики на прошлом запуске. */
    val safeMode: Boolean get() = Files.exists(safe) || runCatching { Files.readString(AppPaths.dataDir.resolve("render.probe")).trimEnd().endsWith("fail") }.getOrDefault(false)

    /** Из настроек: снять безопасный режим, эффекты будут пробоваться при следующем запуске. */
    fun resetSafeMode() { runCatching { Files.deleteIfExists(safe); Files.deleteIfExists(AppPaths.dataDir.resolve("render.probe")) } }

    /** Нормальный выход: сбоя графики не было, даже если приложение проработало меньше 8 секунд. */
    fun onExit() { runCatching { Files.deleteIfExists(pending) } }

    fun choose() {
        val forced = System.getProperty("lyra.effects")
        val windows = System.getProperty("os.name").orEmpty().startsWith("Windows") || forced == "probe" // probe: проверка пути Windows на другой ОС
        val software = System.getProperty("skiko.renderApi").equals("SOFTWARE", true) && forced != "probe"
        var crashed = false
        runCatching {
            Files.createDirectories(AppPaths.dataDir)
            if (Files.exists(pending)) { Files.deleteIfExists(pending); Files.writeString(safe, VERSION); crashed = true }
            // обновление приложения: даём эффектам ещё одну попытку
            else if (Files.exists(safe) && runCatching { Files.readString(safe).trim() }.getOrDefault("") != VERSION) {
                Files.deleteIfExists(safe); AppLog.i("Lyra", "Версия изменилась: безопасный режим графики сброшен, пробуем эффекты снова")
            }
        }
        val effects = when (forced) {
            "on", "force" -> true
            "off" -> false
            else -> windows && !software && !crashed && !Files.exists(safe) && probeOk()
        }
        android.os.Build.VERSION.SDK_INT = if (effects) 33 else 30
        AppLog.i("Lyra", "Эффекты (размытие, шейдеры): ${if (effects) "включены" else "выключены"}${if (crashed) " — прошлый запуск упал в графике" else ""}")
        if (effects) runCatching { Files.writeString(pending, "1") }
    }

    /**
     * Эффекты включаются только после пробы в отдельном процессе ([RenderProbe]): окно с теми же шейдерами и размытием.
     * Результат хранится в render.probe вместе с версией и описанием видеоадаптера; смена версии или видеокарты — новая проба.
     * Нет видеокарты (Microsoft Basic Render, WARP), виртуальная машина или удалённый рабочий стол, падение или зависание пробы — без эффектов.
     */
    private fun probeOk(): Boolean {
        val gpu = gpuSignature()
        val key = "$VERSION|$gpu"
        val file = AppPaths.dataDir.resolve("render.probe")
        runCatching {
            if (Files.exists(file)) {
                val (k, r) = Files.readString(file).trim().split("\n").let { it.first() to it.getOrElse(1) { "" } }
                if (k == key) return r == "ok"
            }
        }
        if (!gpuLooksReal(gpu)) { AppLog.i("Lyra", "Видеоадаптер «$gpu» похож на программный или виртуальный: эффекты выключены"); remember(file, key, false); return false }
        val ok = runCatching { runProbeProcess() }.getOrDefault(false)
        AppLog.i("Lyra", "Проба графики в отдельном процессе: ${if (ok) "успешно" else "не удалась"}")
        remember(file, key, ok)
        return ok
    }

    private fun remember(file: Path, key: String, ok: Boolean) { runCatching { Files.writeString(file, key + "\n" + (if (ok) "ok" else "fail")) } }

    private fun runProbeProcess(): Boolean {
        val home = java.io.File(System.getProperty("java.home"), "bin")
        val exe = listOf("javaw.exe", "java.exe", "java").map { java.io.File(home, it) }.firstOrNull { it.exists() } ?: return false
        val cmd = mutableListOf(exe.absolutePath, "-Xss16m", "-Xmx256m", "-Dfile.encoding=UTF-8", "-cp", System.getProperty("java.class.path"))
        System.getProperty("skiko.renderApi")?.let { cmd += "-Dskiko.renderApi=$it" }
        System.getProperty("lyra.probeArgs")?.split(' ')?.filter { it.isNotBlank() }?.let { cmd += it }
        cmd += "com.volna.music.desktop.RenderProbe"
        val p = ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        if (!p.waitFor(15, java.util.concurrent.TimeUnit.SECONDS)) { p.destroyForcibly(); return false }
        return p.exitValue() == 0
    }

    private fun gpuSignature(): String {
        if (!System.getProperty("os.name").orEmpty().startsWith("Windows")) return "other"
        val names = (0..3).mapNotNull { i ->
            runCatching {
                val p = ProcessBuilder("reg", "query", "HKLM\\SYSTEM\\CurrentControlSet\\Control\\Class\\{4d36e968-e325-11ce-bfc1-08002be10318}\\000$i", "/v", "DriverDesc")
                    .redirectErrorStream(true).start()
                val out = p.inputStream.bufferedReader().readText(); p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)
                Regex("DriverDesc\\s+REG_SZ\\s+(.+)").find(out)?.groupValues?.get(1)?.trim()
            }.getOrNull()
        }
        val remote = System.getenv("SESSIONNAME").orEmpty().startsWith("RDP", true)
        return names.joinToString("+").ifEmpty { "unknown" } + if (remote) "+RDP" else ""
    }

    private fun gpuLooksReal(sig: String): Boolean {
        val bad = listOf("basic", "remote", "rdp", "hyper-v", "virtual", "vmware", "svga", "qxl", "parallels", "warp", "unknown")
        return bad.none { sig.contains(it, ignoreCase = true) }
    }

    /** Окно создано; если Skiko всё же выбрал программное рисование, выключаем эффекты до первого кадра. */
    fun onWindowReady(renderApi: String) {
        if (System.getProperty("lyra.effects") == "force") return // только для проверок падения: эффекты и на программном рисовании
        if (renderApi.equals("SOFTWARE", true) || renderApi.equals("SOFTWARE_FAST", true) || renderApi.equals("SOFTWARE_COMPAT", true)) {
            if (android.os.Build.VERSION.SDK_INT > 30) AppLog.i("Lyra", "Рисование программное ($renderApi): эффекты выключены")
            android.os.Build.VERSION.SDK_INT = 30
        }
    }

    /** Приложение проработало достаточно, графика стабильна. */
    fun markStable() { runCatching { Files.deleteIfExists(pending) } }
}
