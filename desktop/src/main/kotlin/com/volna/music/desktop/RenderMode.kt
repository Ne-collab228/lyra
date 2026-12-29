package com.volna.music.desktop

import com.volna.music.desktop.log.AppLog
import com.volna.music.desktop.platform.displayAdapterNames
import com.volna.music.desktop.platform.primaryAdapterName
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
 * Проба графики идёт в фоне после показа окна: первый запуск новой версии (или после смены видеокарты) проходит без эффектов,
 * они включаются со следующего запуска (на ходу не переключаются: SDK_INT не является состоянием Compose).
 */
object RenderMode {
    /** Служебный ключ Lyra.exe: в собранном комплекте нет java.exe, поэтому пробу запускает сама программа. */
    const val PROBE_KEY = "--render-probe"
    /** Переменная окружения пробы: из неё новая проба не запускается никогда. */
    private const val PROBE_ENV = "LYRA_RENDER_PROBE"
    internal const val PROBE_VSYNC_ENV = "LYRA_RENDER_PROBE_VSYNC"
    private const val PROBE_TIMEOUT_S = 40L

    private val pending: Path get() = AppPaths.dataDir.resolve("render.pending")
    private val safe: Path get() = AppPaths.dataDir.resolve("render.safe")
    private val VERSION: String get() = com.volna.music.BuildConfig.VERSION_NAME

    /** Эффекты выключены из-за сбоя графики на прошлом запуске или непройденной пробы. */
    val safeMode: Boolean get() = safeMode(AppPaths.dataDir, VERSION)

    /** Выключены именно потому, что не пройдена проба: после сброса она сначала повторится, эффекты будут только потом. */
    val probeFailed: Boolean get() = probeFailed(AppPaths.dataDir, VERSION)

    /** Из настроек: снять безопасный режим. */
    fun resetSafeMode() = resetSafeMode(AppPaths.dataDir)

    internal fun safeMode(dir: Path, version: String): Boolean = Files.exists(dir.resolve("render.safe")) || probeFailed(dir, version)

    // неудача пробы прошлой версии не в счёт: для новой версии проба повторяется
    internal fun probeFailed(dir: Path, version: String): Boolean = runCatching {
        val text = Files.readString(dir.resolve("render.probe")).trim()
        text.startsWith("$version|") && text.endsWith("fail")
    }.getOrDefault(false)

    /** Удачный результат пробы сохраняется: иначе после сброса следующий запуск снова прошёл бы без эффектов. */
    internal fun resetSafeMode(dir: Path) {
        runCatching { Files.deleteIfExists(dir.resolve("render.safe")) }
        runCatching {
            val file = dir.resolve("render.probe")
            if (Files.readString(file).trim().endsWith("fail")) Files.delete(file)
        }
    }

    /** Сохранённый результат пробы для [key] (версия и видеоадаптер); null — пробы для него ещё не было. */
    internal fun cachedProbe(file: Path, key: String): Boolean? = runCatching {
        val lines = Files.readString(file).trim().split("\n")
        if (lines.first().trim() == key) lines.getOrElse(1) { "" }.trim() == "ok" else null
    }.getOrNull()

    /** Нормальный выход: сбоя графики не было, даже если приложение проработало меньше 8 секунд. */
    fun onExit() {
        // сначала отметка о выходе: крестик на заставке жмут, пока главный поток ещё идёт к guardStart
        synchronized(pendingLock) {
            exiting = true
            runCatching { Files.deleteIfExists(pending) }
        }
        // недоделанная проба не переживает Lyra (иначе мешала бы обновлению) и не считается неудачной
        probeProcess?.let { kill(it) }
    }

    /**
     * Нужен ли обход зависания драйвера AMD: вертикальная синхронизация выключена, частоту кадров держит
     * [com.volna.music.desktop.ui.FramePacer]. Решается в [configureRendering]; на остальных картах — false.
     */
    var frameLimiter = false
        private set

    /**
     * Вызывать до создания окна (Skiko читает настройку один раз). Только AMD и Direct3D: выключает вертикальную
     * синхронизацию Skiko. С ней на AMD Radeon с Direct3D 12 поток видеодрайвера amdxc64 занимал целое ядро, пока
     * интерфейс стоял на месте или рисовал редко. На других картах и при программном рисовании ничего не меняется.
     * Явно заданное свойство -Dskiko.vsync.enabled (любое значение) отключает весь обход, вместе с ограничителем кадров.
     */
    fun configureRendering() {
        frameLimiter = wantsFrameLimiter(
            windows = System.getProperty("os.name").orEmpty().startsWith("Windows"),
            vsyncProperty = System.getProperty("skiko.vsync.enabled"),
            renderApi = System.getProperty("skiko.renderApi") ?: System.getenv("SKIKO_RENDER_API"),
        ) { amdRendering(gpu, primaryAdapterName(), cachedAdapter(adapterFile, gpu)) }
        if (frameLimiter) System.setProperty("skiko.vsync.enabled", "false")
    }

    internal fun wantsFrameLimiter(windows: Boolean, vsyncProperty: String?, renderApi: String?, amd: () -> Boolean): Boolean =
        windows && vsyncProperty == null && (renderApi.isNullOrBlank() || renderApi.startsWith("DIRECT", ignoreCase = true)) && amd()

    internal fun isAmdAdapter(name: String): Boolean = Regex("""\b(AMD|ATI|Radeon)\b""", RegexOption.IGNORE_CASE).containsMatchIn(name)

    /**
     * На AMD ли будет рисовать Skiko. [lastUsed] — карта, на которой он рисовал в прошлый раз (точнее всего); без неё
     * решают имена из [sig], а если настоящих карт несколько и AMD лишь часть из них — карта основного экрана [primary].
     * Удалённый рабочий стол рисует не видеокартой AMD.
     */
    internal fun amdRendering(sig: String, primary: String?, lastUsed: String?): Boolean {
        val names = sig.split('+')
        if ("RDP" in names) return false
        if (lastUsed != null) return isAmdAdapter(lastUsed)
        val real = names.filter { gpuLooksReal(it) }
        return when (real.count { isAmdAdapter(it) }) {
            0 -> false
            real.size -> true
            else -> primary != null && isAmdAdapter(primary)
        }
    }

    private val adapterFile: Path get() = AppPaths.dataDir.resolve("render.adapter")

    internal fun cachedAdapter(file: Path, sig: String): String? = runCatching {
        val lines = Files.readString(file).trim().split("\n")
        if (lines.first().trim() == sig) lines.getOrNull(1)?.trim()?.ifEmpty { null } else null
    }.getOrNull()

    /** Имя карты из описания Skiko (строка «Video card: …»). */
    internal fun adapterName(rendererInfo: String): String? =
        Regex("""Video card:\s*(.+)""").find(rendererInfo)?.groupValues?.get(1)?.trim()?.ifEmpty { null }

    /** Запоминает карту, на которой Skiko рисует на самом деле: со следующего запуска обход решается по ней. */
    fun rememberAdapter(rendererInfo: String?) {
        val name = rendererInfo?.let(::adapterName) ?: return
        if (cachedAdapter(adapterFile, gpu) == name) return
        runCatching { Files.writeString(adapterFile, gpu + "\n" + name) }
        AppLog.i("Lyra", "Рисует видеокарта «$name», обход для AMD сейчас ${if (frameLimiter) "включён" else "выключен"}")
    }

    /**
     * Наименьшее число кадров прогрева без обхода для AMD (0 — прогрев не нужен), когда он заканчивается — см. [warmupDone].
     * Так было в 0.1.5: после запуска на Direct3D несколько секунд подряд выводятся кадры.
     */
    fun warmupFrames(renderApi: String): Int =
        System.getProperty("lyra.warmupFrames")?.toIntOrNull() ?: if (renderApi == "DIRECT3D") WARMUP_FRAMES else 0

    private const val WARMUP_FRAMES = 600
    private const val WARMUP_MIN_MS = 10_000L
    private const val WARMUP_MAX_MS = 15_000L

    /**
     * Пора ли закончить прогрев: выведено не меньше [minFrames] кадров и окно было на виду не меньше 10 с (на 144 Гц одних
     * кадров мало), но не дольше 15 с (на слабом ПК кадры идут медленно). [shownMs] — только время видимого окна.
     */
    fun warmupDone(frames: Int, shownMs: Long, minFrames: Int): Boolean =
        minFrames <= 0 || shownMs >= WARMUP_MAX_MS || (frames >= minFrames && shownMs >= WARMUP_MIN_MS)

    /** [guard] — сразу поставить отметку защиты от падения; при запуске в трей окна нет, и она ставится позже ([guardStart]). */
    fun choose(guard: Boolean = true) {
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
        if (guard) guardStart()
    }

    /** Перед первым кадром окна: если JVM упадёт в графике, по этой отметке следующий запуск пройдёт без эффектов. */
    fun guardStart() {
        synchronized(pendingLock) {
            // выход уже начался: отметка пережила бы его, и следующий запуск прошёл бы без эффектов
            if (!exiting && android.os.Build.VERSION.SDK_INT > 30) runCatching { Files.writeString(pending, "1") }
        }
    }

    /**
     * Эффекты включаются только после пробы в отдельном процессе ([RenderProbe]): окно с теми же шейдерами и размытием.
     * Результат хранится в render.probe вместе с версией и описанием видеоадаптера; смена версии или видеокарты — новая проба.
     * Нет видеокарты (Microsoft Basic Render, WARP), виртуальная машина или удалённый рабочий стол, падение или зависание пробы — без эффектов.
     * Здесь только читается сохранённый результат; если его нет, проба откладывается до [startPendingProbe].
     */
    private fun probeOk(): Boolean {
        val key = "$VERSION|$gpu"
        val file = AppPaths.dataDir.resolve("render.probe")
        cachedProbe(file, key)?.let { return it }
        if (!gpuLooksReal(gpu)) { AppLog.i("Lyra", "Видеоадаптер «$gpu» похож на программный или виртуальный: эффекты выключены"); remember(file, key, false); return false }
        if (System.getenv(PROBE_ENV) == null) pendingKey = key
        return false
    }

    @Volatile private var pendingKey: String? = null
    @Volatile private var probeProcess: Process? = null
    @Volatile private var exiting = false
    private val pendingLock = Any()

    /** Запускает отложенную пробу в фоновом потоке. Вызывать после показа окна; повторный вызов ничего не делает. */
    fun startPendingProbe() {
        val key = pendingKey ?: return
        pendingKey = null
        Thread({
            val (outcome, detail) = runCatching { runProbeProcess() }.getOrElse { ProbeOutcome.NOT_STARTED to it.toString() }
            if (exiting) return@Thread
            val file = AppPaths.dataDir.resolve("render.probe")
            when (outcome) {
                ProbeOutcome.OK -> { remember(file, key, true); AppLog.i("Lyra", "Проба графики успешна: эффекты включатся со следующего запуска") }
                ProbeOutcome.FAILED -> { remember(file, key, false); AppLog.w("Lyra", "Проба графики не пройдена ($detail): эффекты выключены") }
                // результат не сохраняется: проба повторится при следующем запуске
                ProbeOutcome.NOT_STARTED -> AppLog.w("Lyra", "Проба графики не запустилась ($detail): повторим при следующем запуске")
                ProbeOutcome.INTERRUPTED -> AppLog.i("Lyra", "Проба графики прервана: повторим при следующем запуске")
            }
        }, "lyra-render-probe").apply { isDaemon = true }.start()
    }

    private fun remember(file: Path, key: String, ok: Boolean) { runCatching { Files.writeString(file, key + "\n" + (if (ok) "ok" else "fail")) } }

    internal enum class ProbeOutcome { OK, FAILED, NOT_STARTED, INTERRUPTED }

    /**
     * [started] — проба дошла до своего кода (создала файл-отметку), [finished] — завершилась сама, не по тайм-ауту.
     * Всё, что случилось до отметки, не говорит о графике и эффекты не выключает.
     */
    internal fun probeOutcome(started: Boolean, finished: Boolean, exitCode: Int): ProbeOutcome = when {
        finished && exitCode == RenderProbe.EXIT_INTERRUPTED -> ProbeOutcome.INTERRUPTED
        !started -> ProbeOutcome.NOT_STARTED
        finished && exitCode == 0 -> ProbeOutcome.OK
        else -> ProbeOutcome.FAILED
    }

    /**
     * Команда пробы. В собранной программе это Lyra.exe: путь из свойства jpackage.app-path ([appPath]), а если оно пустое или
     * по нему файла нет (путь с кириллицей мог исказиться) — путь самого процесса ([processPath]). Параметры JVM Lyra.exe берёт
     * из Lyra.cfg, те же, что у приложения. Без упаковки (Gradle) — java из [javaHome] с тем же classpath. null — запускать нечем.
     */
    internal fun probeCommand(appPath: String?, processPath: String?, javaHome: String, classPath: String, jvmArgs: List<String>): List<String>? {
        val own = processPath?.takeIf { java.io.File(it).name.equals("Lyra.exe", ignoreCase = true) }
        if (appPath != null || own != null) return listOfNotNull(appPath, own).firstOrNull { java.io.File(it).isFile }?.let { listOf(it, PROBE_KEY) }
        val exe = listOf("javaw.exe", "java.exe", "java").map { java.io.File(java.io.File(javaHome, "bin"), it) }.firstOrNull { it.isFile } ?: return null
        return listOf(exe.absolutePath, "-Xss16m", "-Xmx256m", "-Dfile.encoding=UTF-8", "-cp", classPath) + jvmArgs + "com.volna.music.desktop.RenderProbe"
    }

    private fun runProbeProcess(): Pair<ProbeOutcome, String> {
        val jvmArgs = listOfNotNull(System.getProperty("skiko.renderApi")?.let { "-Dskiko.renderApi=$it" }) +
            System.getProperty("lyra.probeArgs").orEmpty().split(' ').filter { it.isNotBlank() }
        val command = probeCommand(
            System.getProperty("jpackage.app-path"), ProcessHandle.current().info().command().orElse(null),
            System.getProperty("java.home"), System.getProperty("java.class.path"), jvmArgs,
        ) ?: return ProbeOutcome.NOT_STARTED to "нет файла для запуска"
        // пробе передаётся только имя: она работает в dataDir, а полный путь с кириллицей мог бы исказиться в командной строке
        val markerName = "render.probe.started"
        val marker = AppPaths.dataDir.resolve(markerName)
        Files.deleteIfExists(marker)
        val builder = ProcessBuilder(command + listOf(ProcessHandle.current().pid().toString(), markerName))
            .directory(AppPaths.dataDir.toFile()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD)
        builder.environment()[PROBE_ENV] = "1"
        // проба проверяет ту же настройку синхронизации, с которой рисует само приложение
        System.getProperty("skiko.vsync.enabled")?.let { builder.environment()[PROBE_VSYNC_ENV] = it }
        val p = builder.start()
        probeProcess = p
        val finished = p.waitFor(PROBE_TIMEOUT_S, java.util.concurrent.TimeUnit.SECONDS)
        if (!finished) kill(p)
        val outcome = probeOutcome(Files.exists(marker), finished, if (finished) p.exitValue() else -1)
        runCatching { Files.deleteIfExists(marker) }
        return outcome to if (finished) "код выхода ${p.exitValue()}" else "тайм-аут $PROBE_TIMEOUT_S с"
    }

    /** Lyra.exe запускает JVM дочерним процессом: завершаем и его. */
    private fun kill(p: Process) {
        runCatching { p.descendants().forEach { it.destroyForcibly() } }
        p.destroyForcibly()
    }

    private val gpu: String by lazy { gpuSignature() }

    private fun gpuSignature(): String {
        if (!System.getProperty("os.name").orEmpty().startsWith("Windows")) return "other"
        val names = displayAdapterNames()
        val remote = System.getenv("SESSIONNAME").orEmpty().startsWith("RDP", true)
        return names.joinToString("+").ifEmpty { "unknown" } + if (remote) "+RDP" else ""
    }

    /**
     * [sig] — имена адаптеров через «+» (см. [gpuSignature]). Виртуальный адаптер рядом с настоящей видеокартой (Parsec,
     * виртуальный монитор) не мешает: нужен хотя бы один настоящий. Сеанс удалённого рабочего стола (пометка RDP) выключает всегда.
     */
    internal fun gpuLooksReal(sig: String): Boolean {
        val bad = listOf("basic", "remote", "rdp", "hyper-v", "virtual", "vmware", "svga", "qxl", "parallels", "warp", "unknown")
        val names = sig.split('+')
        if ("RDP" in names) return false
        return names.any { name -> name.isNotBlank() && bad.none { name.contains(it, ignoreCase = true) } }
    }

    /** Окно рисуется процессором: тяжёлому фону (клипу) там не место. */
    var softwareRendering = false
        private set

    /** Почему клипу на фоне на этой машине не место (графика); null — можно. От пробы эффектов и SDK_INT не зависит. */
    fun clipBlocker(): String? = clipBlocker(softwareRendering, safeMode, gpu)

    internal fun clipBlocker(software: Boolean, safe: Boolean, gpuSig: String): String? = when {
        software -> "программное рисование"
        safe -> "безопасный режим графики"
        !gpuLooksReal(gpuSig) -> "виртуальный или удалённый видеоадаптер"
        else -> null
    }

    /** Окно создано; если Skiko всё же выбрал программное рисование, выключаем эффекты до первого кадра. */
    fun onWindowReady(renderApi: String) {
        AppLog.i("Lyra", "Рисование: $renderApi")
        softwareRendering = renderApi.startsWith("SOFTWARE", ignoreCase = true)
        if (System.getProperty("lyra.effects") == "force") return // только для проверок падения: эффекты и на программном рисовании
        if (renderApi.equals("SOFTWARE", true) || renderApi.equals("SOFTWARE_FAST", true) || renderApi.equals("SOFTWARE_COMPAT", true)) {
            if (android.os.Build.VERSION.SDK_INT > 30) AppLog.i("Lyra", "Рисование программное ($renderApi): эффекты выключены")
            android.os.Build.VERSION.SDK_INT = 30
        }
    }

    /** Приложение проработало достаточно, графика стабильна. */
    fun markStable() { runCatching { Files.deleteIfExists(pending) } }
}
