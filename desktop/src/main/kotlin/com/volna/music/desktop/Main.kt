package com.volna.music.desktop

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformTextInputSession
import androidx.compose.ui.window.Tray
import com.volna.music.desktop.ui.DesktopShortcuts
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.loadImageBitmap
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import com.volna.music.desktop.di.AppContainer
import com.volna.music.desktop.log.AppLog
import com.volna.music.desktop.platform.acquireSingleInstance
import com.volna.music.desktop.platform.TRAY_KEY
import com.volna.music.desktop.platform.setTitleBarTheme
import com.volna.music.desktop.ui.BackDispatcher
import com.volna.music.desktop.ui.LyraRoot
import com.volna.music.desktop.ui.SplashColors
import com.volna.music.desktop.ui.StartupSplash
import com.volna.music.desktop.ui.WindowPrefs
import com.volna.music.desktop.ui.bringToFront
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import java.awt.Dimension
import java.io.File
import kotlin.system.exitProcess

/** Считает активные сессии ввода текста (поле с фокусом), чтобы горячие клавиши не мешали набору. */
internal val textInputCounter = object : PlatformTextInputInterceptor {
    override suspend fun interceptStartInputMethod(request: PlatformTextInputMethodRequest, nextHandler: PlatformTextInputSession): Nothing {
        DesktopShortcuts.textInputs.incrementAndGet()
        try { nextHandler.startInputMethod(request) } finally { DesktopShortcuts.textInputs.decrementAndGet() }
    }
}

/** Страховка выхода: если сохранение или закрытие зависло, процесс всё равно завершается. */
private fun startExitWatchdog() {
    Thread({
        try { Thread.sleep(3000) } catch (_: InterruptedException) {}
        AppLog.w("Lyra", "Выход затянулся дольше 3 с, завершаю принудительно")
        Runtime.getRuntime().halt(0)
    }, "lyra-exit-watchdog").apply { isDaemon = true }.start()
}

@OptIn(FlowPreview::class, ExperimentalComposeUiApi::class)
fun main(args: Array<String>) {
    // проба графики в отдельном процессе (см. RenderMode): до журнала, блокировки единственного экземпляра и данных пользователя
    if (args.firstOrNull() == RenderMode.PROBE_KEY) { RenderProbe.main(args.drop(1).toTypedArray()); exitProcess(0) }
    // проверка установленной копии без окна: см. SelfTest; вызывается установочным тестом на CI
    if ("--self-test" in args) exitProcess(SelfTest.run())
    // просьба завершить работающую копию (установщик перед обновлением): до захвата блокировки единственного экземпляра
    if ("--quit" in args) { com.volna.music.desktop.platform.requestRunningInstanceExit(AppPaths.dataDir); exitProcess(0) }
    // удаление программы: завершить скрытый браузер, если он пережил приложение
    if ("--stop-browser" in args) { com.volna.music.desktop.platform.stopKeptBrowser(AppPaths.dataDir); exitProcess(0) }
    // архив классов для быстрого запуска: строит установщик после копирования файлов
    if (StartupArchive.KEY in args) exitProcess(StartupArchive.build())
    StartupTrace.mark("main")
    AppLog.init(AppPaths.logsDir)
    // распаковка нативных библиотек FFmpeg — в папку данных приложения, а не в %TEMP%
    System.setProperty("org.bytedeco.javacpp.cachedir", java.io.File(AppPaths.dataDir.toFile(), "natives").absolutePath)
    val mainThread = Thread.currentThread()
    Thread.setDefaultUncaughtExceptionHandler { t, e ->
        AppLog.e("Crash", "Необработанное исключение в потоке ${t.name}", e)
        // заставка поверх всех окон не должна закрывать сообщение об ошибке
        StartupSplash.dismiss()
        // без главного потока приложения нет: иначе остался бы невидимый (или с одной заставкой) процесс, занявший место единственной копии
        if (t === mainThread) exitProcess(1)
    }
    AppLog.i("Lyra", "Запуск, версия ${com.volna.music.BuildConfig.VERSION_NAME}, ${System.getProperty("os.name")} ${System.getProperty("os.arch")}, Java ${System.getProperty("java.version")}")

    // запуск вместе с Windows: без окна, только значок в трее (если трея нет — как обычно)
    val inTray = TRAY_KEY in args && java.awt.SystemTray.isSupported()
    val instance = acquireSingleInstance(AppPaths.dataDir, activateRunning = !inTray)
    if (!instance.isPrimary) {
        AppLog.i("Lyra", if (inTray) "Уже запущена другая копия" else "Уже запущена другая копия; она выведена на передний план")
        exitProcess(0)
    }
    // Окно с логотипом сразу: всё остальное (контейнер, Compose, Skia) собирается уже под ним
    val splashColors = File(AppPaths.filesDir, "splash.txt")
    if (inTray) {
        AppLog.i("Lyra", "Запуск в трей")
        StartupTrace.skip()
    } else {
        instance.onActivate { StartupSplash.toFront() }
        StartupSplash.show(splashColors) { RenderMode.onExit(); exitProcess(0) }
        StartupTrace.onFirstFrame = StartupSplash::dismiss
    }
    // остатки прошлого входа (папка профиля Edge и т.п.) убираются при старте
    com.volna.music.desktop.platform.cleanupLoginLeftovers(AppPaths.dataDir, AppLog.logger)
    com.volna.music.ui.Features.downloads = false
    RenderMode.configureRendering()
    RenderMode.choose(guard = !inTray)
    AppLog.i("Lyra", "Создаю контейнер")
    val container = AppContainer()
    com.volna.music.desktop.debug.DemoMode.install(container)
    AppLog.i("Lyra", "Контейнер создан")
    StartupTrace.mark("контейнер")
    container.applyFirstRunDefaults()
    StartupTrace.mark("плеер")
    com.volna.music.desktop.ui.LowPower.mode = com.volna.music.desktop.ui.LowPowerMode.of(com.volna.music.desktop.di.DesktopPrefs(container.context).lowPower)
    AppLog.i("Lyra", "Меньше нагрузки: ${com.volna.music.desktop.ui.LowPower.mode.title}, сейчас ${if (com.volna.music.desktop.ui.LowPower.enabled) "включено" else "выключено"}")
    val icon = BitmapPainter(Thread.currentThread().contextClassLoader.getResourceAsStream("icons/lyra-logo.png")!!.use { loadImageBitmap(it) })
    val back = BackDispatcher()

    // запись автозапуска, ведущая в никуда (программу переставили в другую папку), переписывается; новая не создаётся
    container.appScope.launch(kotlinx.coroutines.Dispatchers.IO) { container.autostart.repair() }

    container.remote.setEnabled(com.volna.music.desktop.di.DesktopPrefs(container.context).minecraftRemote)

    com.volna.music.desktop.debug.AutoDriver.startIfRequested()
    AppLog.i("Lyra", "Запускаю окно")
    StartupTrace.mark("запуск окна")
    application(exitProcessOnExit = false) {
        val state = remember { WindowPrefs.load().toState() }
        LaunchedEffect(state) {
            snapshotFlow { WindowPrefs.of(state) }.debounce(500).collect { WindowPrefs.save(it) }
        }
        var visible by remember { mutableStateOf(!inTray) }
        // при запуске в трей окно не создаётся вовсе (ни Compose, ни Skia: ядро не занято), пока его не попросят открыть
        var opened by remember { mutableStateOf(!inTray) }
        val show = remember { { opened = true; visible = true; state.isMinimized = false } }
        val hiddenByDriver = com.volna.music.desktop.debug.AutoDriver.forceHidden
        LaunchedEffect(hiddenByDriver) { if (opened) visible = !hiddenByDriver }
        var exiting by remember { mutableStateOf(false) }
        // выход: окно закрывается сразу, данные сохраняются после, а процесс завершается не позже чем через ~3 с
        val quit = remember { { WindowPrefs.save(WindowPrefs.of(state)); RenderMode.onExit(); startExitWatchdog(); exiting = true } }
        if (exiting) { LaunchedEffect(Unit) { exitApplication() }; return@application }
        // просьба завершить копию (Lyra.exe --quit, установщик): сохранить и выйти, даже если окно спрятано в трее
        LaunchedEffect(Unit) { instance.onExitRequest { quit() } }
        val windowActive = visible && !state.isMinimized && !com.volna.music.desktop.debug.AutoDriver.forceInactive
        // свёрнутое и спрятанное окно: клип на фоне перестаёт качаться и декодироваться (кадры окна тут могут уже не идти)
        LaunchedEffect(windowActive) { container.clips.setWindowActive(windowActive) }
        DesktopShortcuts.closeToTray = remember { com.volna.music.desktop.di.DesktopPrefs(container.context).closeToTray }
        val trayOk = remember { androidx.compose.ui.window.isTraySupported }
        // значок в трее ставится после первого кадра окна: до него он только задерживал бы окно
        var shellShown by remember { mutableStateOf(inTray) }
        if (trayOk && (shellShown || !visible)) {
            Tray(
                icon = icon, tooltip = "Lyra",
                onAction = { if (opened) visible = true else show() },
                menu = {
                    Item("Открыть Lyra") { if (opened) visible = true else show() }
                    Separator()
                    Item("Играть / пауза") { container.player.togglePlayPause() }
                    Item("Следующий трек") { container.player.next() }
                    Item("Предыдущий трек") { container.player.previous() }
                    Separator()
                    Item("Выход") { quit() }
                },
            )
        }
        if (!opened) {
            // повторный щелчок по ярлыку; у открытого окна обработчик свой (ниже)
            LaunchedEffect(Unit) {
                instance.onActivate { show() }
                container.remote.onShow = { java.awt.EventQueue.invokeLater { show() } }
            }
            return@application
        }
        remember { if (inTray) RenderMode.guardStart(); 0 }
        Window(
            visible = visible,
            onCloseRequest = {
                if (trayOk && DesktopShortcuts.closeToTray) { WindowPrefs.save(WindowPrefs.of(state)); visible = false } else quit()
            },
            state = state,
            title = "Lyra",
            icon = icon,
            onPreviewKeyEvent = { e ->
                // Esc и Alt+← — «назад»
                val isBack = e.type == KeyEventType.KeyDown && (e.key == Key.Escape || (e.isAltPressed && e.key == Key.DirectionLeft))
                (isBack && com.volna.music.ui.components.DesktopPopups.open == 0 && back.dispatch()) || DesktopShortcuts.onPreviewKey(e)
            },
        ) {
            StartupTrace.mark("окно создано")
            window.minimumSize = Dimension(WindowPrefs.MIN_WIDTH, WindowPrefs.MIN_HEIGHT)
            remember { StartupSplash.coverRealWindow(); 0 }
            LaunchedEffect(Unit) {
                androidx.compose.runtime.withFrameNanos { }
                androidx.compose.runtime.withFrameNanos { }
                shellShown = true
                // открыли из трея: окно создано фоновым процессом и само вперёд не выйдет
                if (inTray) java.awt.EventQueue.invokeLater { bringToFront(window) }
            }
            // окно видно, но не в фокусе: декоративные анимации идут реже
            val focused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
            // клип на фоне: окно нужно знать, чтобы заметить, что его целиком закрыли; смена фокуса — повод проверить сразу
            LaunchedEffect(Unit) { container.windowHandle = com.volna.music.desktop.platform.nativeWindowHandle(window) }
            LaunchedEffect(focused) { container.clips.recheck() }
            val lowPower = com.volna.music.desktop.ui.LowPower.enabled
            LaunchedEffect(focused) { if (!focused) DesktopShortcuts.releaseKeys() }
            LaunchedEffect(focused, lowPower) {
                com.volna.music.ui.components.DesktopMotion.fps = System.getProperty("lyra.motionFps")?.toIntOrNull() ?: com.volna.music.desktop.ui.LowPower.motionFps(focused, lowPower)
                com.volna.music.ui.components.DesktopMotion.still = lowPower
            }
            LaunchedEffect(Unit) {
                // на AMD вертикальная синхронизация выключена (см. RenderMode.configureRendering), частоту кадров держит ограничитель
                val pacer = if (RenderMode.frameLimiter) {
                    com.volna.music.desktop.ui.FramePacer.install(window) { com.volna.music.desktop.ui.LowPower.enabled }
                } else null
                // прогрев Direct3D: подряд выводятся кадры. С ограничителем они идут без задержек, пока их не наберётся
                // достаточно (FramePacer.WARMUP_FRAMES); без него — как было в 0.1.5 (RenderMode.warmupDone).
                // Свёрнутое и спрятанное окно кадров не выводит: прогрев ждёт, пока его снова покажут
                val minFrames = if (pacer == null) RenderMode.warmupFrames(runCatching { window.renderApi.name }.getOrDefault("UNKNOWN")) else 0
                var frames = 0
                var shownNanos = 0L
                var previous = 0L
                while (
                    if (pacer != null) !pacer.warm && shownNanos < 15_000_000_000L
                    else !RenderMode.warmupDone(frames, shownNanos / 1_000_000, minFrames)
                ) {
                    if (!visible || state.isMinimized) {
                        previous = 0L
                        kotlinx.coroutines.delay(200)
                    } else androidx.compose.runtime.withFrameNanos { now ->
                        // долгий разрыв между кадрами (сон компьютера, зависание) за работу не считается
                        if (previous != 0L) shownNanos += (now - previous).coerceAtMost(250_000_000L)
                        previous = now
                        frames++
                    }
                }
                pacer?.finishWarmup()
                if (frames > 0) AppLog.i("Lyra", "Прогрев графики закончен: ${pacer?.frames ?: frames} кадров")
                RenderMode.rememberAdapter(com.volna.music.desktop.ui.FramePacer.rendererInfo(window))
            }
            remember { RenderMode.onWindowReady(runCatching { window.renderApi.name }.getOrDefault("UNKNOWN")); 0 }
            LaunchedEffect(Unit) { kotlinx.coroutines.delay(8000); RenderMode.markStable() }
            // проба графики, если её ещё не было: в фоне, чтобы не задерживать показ окна
            LaunchedEffect(Unit) { kotlinx.coroutines.delay(3000); RenderMode.startPendingProbe() }
            LaunchedEffect(Unit) {
                // второй запуск и команда мода: показать окно из трея и из свёрнутого состояния
                val reveal = {
                    visible = true
                    state.isMinimized = false
                    java.awt.EventQueue.invokeLater { window.isVisible = true; window.isMinimized = false; bringToFront(window) }
                }
                instance.onActivate(reveal)
                container.remote.onShow = reveal
            }
            // пока в поле ввода идёт набор текста, пробел и Ctrl+стрелки/Ctrl+L остаются обычными клавишами текста
            InterceptPlatformTextInput(textInputCounter) {
                LyraRoot(container, back, windowActive) { dark, background, bottomEdge ->
                    setTitleBarTheme(window, dark, background.toArgb())
                    SplashColors.save(splashColors, SplashColors(dark, background.toArgb()))
                    com.volna.music.desktop.ui.paintWindowBackground(window, bottomEdge.toArgb())
                }
            }
        }
    }
    RenderMode.onExit()
    container.close()
    instance.close()
    AppLog.i("Lyra", "Выход")
    exitProcess(0)
}
