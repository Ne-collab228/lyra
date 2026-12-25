package com.volna.music.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.volna.music.ui.components.WaveBackground
import com.volna.music.ui.screens.home.WaveHeroBackground
import kotlinx.coroutines.delay
import kotlin.system.exitProcess

/**
 * Проба графики в ОТДЕЛЬНОМ процессе (запускает [RenderMode] перед первым включением эффектов).
 * Рисует крошечное окно с теми же шейдерами и размытием, что использует интерфейс. Если драйвер, WARP или удалённый рабочий стол
 * роняют процесс (например, переполнение стека в Skia), падает только проба, а Lyra просто работает без эффектов.
 * Код выхода 0 — кадры нарисованы без сбоев, [EXIT_INTERRUPTED] — пробу прервали, результата нет.
 * Аргументы: PID запустившей Lyra и имя файла-отметки «проба началась» в рабочей папке. Данные пользователя не читаются и не пишутся.
 */
object RenderProbe {
    const val EXIT_INTERRUPTED = 3

    @JvmStatic
    fun main(args: Array<String>) {
        args.getOrNull(1)?.let { runCatching { java.io.File(it).writeText("1") } }
        // проба не должна оставаться после выхода Lyra и не должна висеть бесконечно
        args.getOrNull(0)?.toLongOrNull()?.let { pid ->
            val parent = ProcessHandle.of(pid)
            if (!parent.isPresent) Runtime.getRuntime().halt(EXIT_INTERRUPTED)
            parent.get().onExit().thenRun { Runtime.getRuntime().halt(EXIT_INTERRUPTED) }
        }
        Thread { Thread.sleep(60_000); Runtime.getRuntime().halt(4) }.apply { isDaemon = true }.start()
        android.os.Build.VERSION.SDK_INT = 33
        System.getenv(RenderMode.PROBE_VSYNC_ENV)?.let { System.setProperty("skiko.vsync.enabled", it) }
        Thread.setDefaultUncaughtExceptionHandler { _, _ -> Runtime.getRuntime().halt(2) }
        application(exitProcessOnExit = false) {
            Window(
                // окно закрыли снаружи (taskkill установщика): кадры не проверены
                onCloseRequest = { Runtime.getRuntime().halt(EXIT_INTERRUPTED) }, undecorated = true, focusable = false, title = "Lyra probe",
                state = rememberWindowState(size = DpSize(96.dp, 96.dp), position = WindowPosition(-4000.dp, -4000.dp)),
            ) {
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.ui.platform.LocalContext provides android.content.Context(java.io.File(System.getProperty("java.io.tmpdir"))),
                ) { Box(Modifier.fillMaxSize().background(Color.Black)) {
                    WaveHeroBackground(playing = true, modifier = Modifier.fillMaxSize())
                    WaveBackground(Modifier.fillMaxSize().graphicsLayer { renderEffect = BlurEffect(12f, 12f, TileMode.Clamp) }, Color.Red, Color.Green, Color.Blue)
                } }
                LaunchedEffect(Unit) { delay(2000); exitApplication() }
            }
        }
        exitProcess(0)
    }
}
