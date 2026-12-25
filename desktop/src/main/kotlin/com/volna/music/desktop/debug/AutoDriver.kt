package com.volna.music.desktop.debug

import com.volna.music.desktop.log.AppLog
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import java.awt.Robot
import java.awt.Toolkit
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.Rectangle
import java.io.File
import javax.imageio.ImageIO

/**
 * Только для проверок на CI/в контейнере: если задано `-Dlyra.driver=<файл сценария>`, выполняет команды из файла
 * через java.awt.Robot. Команды: wait MS, move X Y, click X Y, rclick X Y, dclick X Y, wheel X Y N (N>0 вниз),
 * drag X1 Y1 X2 Y2, key NAME (или сочетание ctrl+f, shift+tab, alt+left), type TEXT, shot PATH, inactive/active (замеры без окна). В обычном запуске не используется.
 */
object AutoDriver {
    /** Только для замеров: команда `inactive`/`active` имитирует окно, спрятанное в трей. */
    /** Только для проверок: `hide`/`show` имитируют окно, спрятанное в трей (visible = false). */
    var forceHidden by androidx.compose.runtime.mutableStateOf(false)
    var forceInactive by androidx.compose.runtime.mutableStateOf(false)

    fun startIfRequested() {
        val path = System.getProperty("lyra.driver") ?: return
        Thread({
            try {
                val robot = Robot()
                File(path).readLines().filter { it.isNotBlank() && !it.startsWith("#") }.forEach { line ->
                    val p = line.trim().split(" ", limit = 3)
                    when (p[0]) {
                        "hide" -> forceHidden = true
                        "show" -> forceHidden = false
                        "inactive" -> forceInactive = true
                        "active" -> forceInactive = false
                        "wait" -> Thread.sleep(p[1].toLong())
                        "move" -> robot.mouseMove(p[1].toInt(), p[2].toInt())
                        "click" -> {
                            robot.mouseMove(p[1].toInt(), p[2].toInt()); Thread.sleep(150)
                            robot.mousePress(InputEvent.BUTTON1_DOWN_MASK); Thread.sleep(60); robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
                        }
                        "rclick" -> {
                            robot.mouseMove(p[1].toInt(), p[2].toInt()); Thread.sleep(150)
                            robot.mousePress(InputEvent.BUTTON3_DOWN_MASK); Thread.sleep(60); robot.mouseRelease(InputEvent.BUTTON3_DOWN_MASK)
                        }
                        "dclick" -> {
                            robot.mouseMove(p[1].toInt(), p[2].toInt()); Thread.sleep(150)
                            repeat(2) { robot.mousePress(InputEvent.BUTTON1_DOWN_MASK); Thread.sleep(40); robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK); Thread.sleep(60) }
                        }
                        "wheel" -> {
                            val q = line.trim().split(" ")
                            robot.mouseMove(q[1].toInt(), q[2].toInt()); Thread.sleep(150)
                            robot.mouseWheel(q[3].toInt())
                        }
                        "drag" -> {
                            val q = line.trim().split(" ").drop(1).map { it.toInt() }
                            robot.mouseMove(q[0], q[1]); Thread.sleep(200)
                            robot.mousePress(InputEvent.BUTTON1_DOWN_MASK); Thread.sleep(150)
                            val steps = 20
                            for (i in 1..steps) { robot.mouseMove(q[0] + (q[2] - q[0]) * i / steps, q[1] + (q[3] - q[1]) * i / steps); Thread.sleep(30) }
                            Thread.sleep(150); robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
                        }
                        "key" -> {
                            val parts = p[1].split("+")
                            val codes = parts.map { KeyEvent::class.java.getField("VK_" + when (val n = it.uppercase()) { "CTRL" -> "CONTROL"; "ESC" -> "ESCAPE"; else -> n }).getInt(null) }
                            codes.forEach { robot.keyPress(it); Thread.sleep(30) }
                            Thread.sleep(40)
                            codes.reversed().forEach { robot.keyRelease(it); Thread.sleep(20) }
                        }
                        "type" -> p[1].let { _ ->
                            val text = line.trim().removePrefix("type ")
                            for (ch in text) {
                                val code = KeyEvent.getExtendedKeyCodeForChar(ch.code)
                                if (ch.isUpperCase()) robot.keyPress(KeyEvent.VK_SHIFT)
                                robot.keyPress(code); Thread.sleep(60); robot.keyRelease(code); Thread.sleep(90)
                                if (ch.isUpperCase()) robot.keyRelease(KeyEvent.VK_SHIFT)
                            }
                        }
                        "shot" -> {
                            val size = Toolkit.getDefaultToolkit().screenSize
                            ImageIO.write(robot.createScreenCapture(Rectangle(size)), "png", File(p[1]))
                        }
                    }
                }
            } catch (e: Throwable) { AppLog.e("AutoDriver", "сценарий прерван", e) }
        }, "lyra-auto-driver").apply { isDaemon = true }.start()
    }
}
