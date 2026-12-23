package com.volna.music.desktop.platform

import com.sun.jna.Native
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.Kernel32Util
import com.sun.jna.platform.win32.WinBase
import com.sun.jna.platform.win32.WinNT
import com.sun.jna.win32.StdCallLibrary

/** Сведения о компьютере и ожидание обновления экрана: то, чего нет в Java. Всё на ошибке возвращает «не знаю». */

private interface DwmFlushApi : StdCallLibrary {
    fun DwmFlush(): Int
}

private val dwmFlush: DwmFlushApi? by lazy { runCatching { Native.load("dwmapi", DwmFlushApi::class.java) }.getOrNull() }

/** Ждёт следующего обновления экрана композитором Windows. false — ждать нечем. */
fun waitForScreenRefresh(): Boolean = runCatching { dwmFlush?.DwmFlush() == 0 }.getOrDefault(false)

/** Число физических ядер процессора; null, если узнать не удалось. */
fun physicalCoreCount(): Int? = runCatching {
    Kernel32Util.getLogicalProcessorInformation()
        .count { it.relationship == WinNT.LOGICAL_PROCESSOR_RELATIONSHIP.RelationProcessorCore }
        .takeIf { it > 0 }
}.getOrNull()

/** Объём оперативной памяти в мегабайтах; null, если узнать не удалось. */
fun totalMemoryMb(): Long? = runCatching {
    val status = WinBase.MEMORYSTATUSEX()
    if (Kernel32.INSTANCE.GlobalMemoryStatusEx(status)) status.ullTotalPhys.toLong() / (1024 * 1024) else null
}.getOrNull()
