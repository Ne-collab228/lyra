package com.volna.music.desktop.platform

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.Kernel32Util
import com.sun.jna.platform.win32.WinBase
import com.sun.jna.platform.win32.WinNT
import com.sun.jna.platform.win32.WinReg
import com.sun.jna.win32.StdCallLibrary

/** Сведения о компьютере и ожидание обновления экрана: то, чего нет в Java. Всё на ошибке возвращает «не знаю». */

private interface DwmFlushApi : StdCallLibrary {
    fun DwmFlush(): Int
}

private val dwmFlush: DwmFlushApi? by lazy { runCatching { Native.load("dwmapi", DwmFlushApi::class.java) }.getOrNull() }

@Structure.FieldOrder("cb", "deviceName", "deviceString", "stateFlags", "deviceId", "deviceKey")
internal class DisplayDevice : Structure() {
    @JvmField var cb = 0
    @JvmField var deviceName = CharArray(32)
    @JvmField var deviceString = CharArray(128)
    @JvmField var stateFlags = 0
    @JvmField var deviceId = CharArray(128)
    @JvmField var deviceKey = CharArray(128)
}

private interface DisplayApi : StdCallLibrary {
    fun EnumDisplayDevicesW(device: Pointer?, index: Int, info: DisplayDevice, flags: Int): Boolean
}

private const val PRIMARY_DEVICE = 0x4

private interface ForegroundApi : StdCallLibrary {
    fun AllowSetForegroundWindow(processId: Int): Boolean
}

/** Разрешает процессу [processId] вывести своё окно на передний план (действует до следующего ввода пользователя). */
internal fun allowForeground(processId: Int) {
    if (!isWindows()) return
    runCatching { Native.load("user32", ForegroundApi::class.java).AllowSetForegroundWindow(processId) }
}

/** Видеокарта основного экрана; null, если узнать не удалось. */
fun primaryAdapterName(): String? = runCatching {
    val api = Native.load("user32", DisplayApi::class.java)
    for (i in 0 until 16) {
        val d = DisplayDevice().apply { cb = size() }
        if (!api.EnumDisplayDevicesW(null, i, d, 0)) break
        if (d.stateFlags and PRIMARY_DEVICE != 0) return@runCatching Native.toString(d.deviceString).ifEmpty { null }
    }
    null
}.getOrNull()

/**
 * Названия видеоадаптеров из реестра (первые четыре записи класса «Видеоадаптеры»), только чтение. Напрямую, а не через
 * `reg query`: четыре запуска reg.exe стоили запуску Lyra пятой части секунды.
 */
fun displayAdapterNames(): List<String> = (0..3).mapNotNull { i ->
    runCatching {
        Advapi32Util.registryGetStringValue(
            WinReg.HKEY_LOCAL_MACHINE,
            "SYSTEM\\CurrentControlSet\\Control\\Class\\{4d36e968-e325-11ce-bfc1-08002be10318}\\000$i",
            "DriverDesc",
        ).trim().ifEmpty { null }
    }.getOrNull()
}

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
