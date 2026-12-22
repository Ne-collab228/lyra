package com.volna.music.desktop.debug

import com.volna.music.desktop.log.AppLog
import java.awt.Robot
import java.awt.Toolkit
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.Rectangle
import java.io.File
import javax.imageio.ImageIO

/**
 * Только для проверок на CI/в контейнере: если задано `-Dlyra.driver=<файл сценария>`, выполняет команды из файла
 * (click X Y, key NAME, type TEXT, wait MS, shot PATH) через java.awt.Robot. В обычном запуске не используется.
 */
object AutoDriver {
    fun startIfRequested() {
        val path = System.getProperty("lyra.driver") ?: return
        Thread({
            try {
                val robot = Robot()
                File(path).readLines().filter { it.isNotBlank() && !it.startsWith("#") }.forEach { line ->
                    val p = line.trim().split(" ", limit = 3)
                    when (p[0]) {
                        "wait" -> Thread.sleep(p[1].toLong())
                        "move" -> robot.mouseMove(p[1].toInt(), p[2].toInt())
                        "click" -> {
                            robot.mouseMove(p[1].toInt(), p[2].toInt()); Thread.sleep(150)
                            robot.mousePress(InputEvent.BUTTON1_DOWN_MASK); Thread.sleep(60); robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
                        }
                        "key" -> {
                            val code = KeyEvent::class.java.getField("VK_" + p[1].uppercase()).getInt(null)
                            robot.keyPress(code); Thread.sleep(40); robot.keyRelease(code)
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
