package com.volna.music.desktop

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.window.Tray
import com.volna.music.desktop.ui.DesktopShortcuts
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.painter.BitmapPainter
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
import com.volna.music.desktop.ui.BackDispatcher
import com.volna.music.desktop.ui.LyraRoot
import com.volna.music.desktop.ui.WindowPrefs
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import java.awt.Dimension
import kotlin.system.exitProcess

@OptIn(FlowPreview::class)
fun main(args: Array<String>) {
    // проверка установленной копии без окна: см. SelfTest; вызывается установочным тестом на CI
    if ("--self-test" in args) exitProcess(SelfTest.run())
    // просьба завершить работающую копию (установщик перед обновлением): до захвата блокировки единственного экземпляра
    if ("--quit" in args) { com.volna.music.desktop.platform.requestRunningInstanceExit(AppPaths.dataDir); exitProcess(0) }
    AppLog.init(AppPaths.logsDir)
    // распаковка нативных библиотек FFmpeg — в папку данных приложения, а не в %TEMP%
    System.setProperty("org.bytedeco.javacpp.cachedir", java.io.File(AppPaths.dataDir.toFile(), "natives").absolutePath)
    Thread.setDefaultUncaughtExceptionHandler { t, e -> AppLog.e("Crash", "Необработанное исключение в потоке ${t.name}", e) }
    AppLog.i("Lyra", "Запуск, версия ${com.volna.music.BuildConfig.VERSION_NAME}, ${System.getProperty("os.name")} ${System.getProperty("os.arch")}, Java ${System.getProperty("java.version")}")

    val instance = acquireSingleInstance(AppPaths.dataDir)
    if (instance.isPrimary) com.volna.music.desktop.platform.cleanupLoginLeftovers(AppPaths.dataDir, AppLog.logger)
    if (!instance.isPrimary) {
        AppLog.i("Lyra", "Уже запущена другая копия; она выведена на передний план")
        exitProcess(0)
    }
    com.volna.music.ui.Features.downloads = false
    RenderMode.choose()
    AppLog.i("Lyra", "Создаю контейнер")
    val container = AppContainer()
    com.volna.music.desktop.debug.DemoMode.install(container)
    AppLog.i("Lyra", "Контейнер создан")
    container.applyFirstRunDefaults()
    val icon = BitmapPainter(Thread.currentThread().contextClassLoader.getResourceAsStream("icons/lyra-logo.png")!!.use { loadImageBitmap(it) })
    val back = BackDispatcher()

    com.volna.music.desktop.debug.AutoDriver.startIfRequested()
    AppLog.i("Lyra", "Запускаю окно")
    application(exitProcessOnExit = false) {
        val state = remember { WindowPrefs.load().toState() }
        LaunchedEffect(state) {
            snapshotFlow { WindowPrefs.of(state) }.debounce(500).collect { WindowPrefs.save(it) }
        }
        var visible by remember { mutableStateOf(true) }
        DesktopShortcuts.closeToTray = remember { com.volna.music.desktop.di.DesktopPrefs(container.context).closeToTray }
        val trayOk = remember { androidx.compose.ui.window.isTraySupported }
        if (trayOk) {
            Tray(
                icon = icon, tooltip = "Lyra",
                onAction = { visible = true },
                menu = {
                    Item("Открыть Lyra") { visible = true }
                    Separator()
                    Item("Играть / пауза") { container.player.togglePlayPause() }
                    Item("Следующий трек") { container.player.next() }
                    Item("Предыдущий трек") { container.player.previous() }
                    Separator()
                    Item("Выход") { WindowPrefs.save(WindowPrefs.of(state)); exitApplication() }
                },
            )
        }
        Window(
            visible = visible,
            onCloseRequest = {
                WindowPrefs.save(WindowPrefs.of(state))
                if (trayOk && DesktopShortcuts.closeToTray) visible = false else exitApplication()
            },
            state = state,
            title = "Lyra",
            icon = icon,
            onKeyEvent = { e -> DesktopShortcuts.onKey(e) },
            onPreviewKeyEvent = { e ->
                // Esc и Alt+← — «назад»
                val isBack = e.type == KeyEventType.KeyDown && (e.key == Key.Escape || (e.isAltPressed && e.key == Key.DirectionLeft))
                isBack && com.volna.music.ui.components.DesktopPopups.open == 0 && back.dispatch()
            },
        ) {
            window.minimumSize = Dimension(WindowPrefs.MIN_WIDTH, WindowPrefs.MIN_HEIGHT)
            remember { RenderMode.onWindowReady(runCatching { window.renderApi.name }.getOrDefault("UNKNOWN")); 0 }
            LaunchedEffect(Unit) { kotlinx.coroutines.delay(8000); RenderMode.markStable() }
            LaunchedEffect(Unit) { instance.onExitRequest { WindowPrefs.save(WindowPrefs.of(state)); exitApplication() } }
            LaunchedEffect(Unit) { instance.onActivate { window.isMinimized = false; window.toFront(); window.requestFocus() } }
            LyraRoot(container, back)
        }
    }
    container.close()
    instance.close()
    AppLog.i("Lyra", "Выход")
    exitProcess(0)
}
