package com.volna.music.desktop.ui

import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import com.volna.music.desktop.AppPaths
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.awt.GraphicsEnvironment
import java.io.File

/** Размер, положение и «развёрнуто» окна: сохраняется в window.json и восстанавливается при запуске (с проверкой, что окно видно на экране). */
@Serializable
data class WindowPrefs(
    val width: Int = 1280,
    val height: Int = 800,
    val x: Int? = null,
    val y: Int? = null,
    val maximized: Boolean = false,
) {
    fun toState(): WindowState {
        // без сохранённого места — по центру, там же, где заставка (StartupSplash)
        val pos = savedPosition()?.let { WindowPosition(it.x.dp, it.y.dp) } ?: WindowPosition(Alignment.Center)
        return WindowState(
            placement = if (maximized) WindowPlacement.Maximized else WindowPlacement.Floating,
            position = pos,
            size = DpSize(width.coerceAtLeast(MIN_WIDTH).dp, height.coerceAtLeast(MIN_HEIGHT).dp),
        )
    }

    /** Сохранённое место окна, если оно всё ещё на экране. */
    fun savedPosition(): java.awt.Point? = if (x != null && y != null && isVisible(x, y)) java.awt.Point(x, y) else null

    private fun isVisible(x: Int, y: Int): Boolean = runCatching {
        if (GraphicsEnvironment.isHeadless()) return@runCatching true
        GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.any { d ->
            val b = d.defaultConfiguration.bounds
            x + 100 > b.x && x < b.x + b.width - 100 && y >= b.y - 10 && y < b.y + b.height - 100
        }
    }.getOrDefault(true)

    companion object {
        const val MIN_WIDTH = 960
        const val MIN_HEIGHT = 600
        private val json = Json { ignoreUnknownKeys = true }
        private val file get() = File(AppPaths.filesDir, "window.json")

        fun load(): WindowPrefs = runCatching { json.decodeFromString(serializer(), file.readText()) }.getOrDefault(WindowPrefs())

        fun of(state: WindowState): WindowPrefs {
            val old = load()
            val maximized = state.placement == WindowPlacement.Maximized
            val pos = state.position
            // в «развёрнутом» виде размер/позицию не затираем: при следующем запуске окно вернётся к обычным
            return if (maximized) old.copy(maximized = true) else WindowPrefs(
                width = state.size.width.value.toInt(), height = state.size.height.value.toInt(),
                x = if (pos.isSpecified) pos.x.value.toInt() else old.x,
                y = if (pos.isSpecified) pos.y.value.toInt() else old.y,
                maximized = false,
            )
        }

        fun save(p: WindowPrefs) {
            runCatching { file.parentFile.mkdirs(); file.writeText(json.encodeToString(serializer(), p)) }
        }
    }
}
