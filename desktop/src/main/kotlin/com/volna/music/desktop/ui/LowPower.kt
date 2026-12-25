package com.volna.music.desktop.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.volna.music.desktop.platform.physicalCoreCount
import com.volna.music.desktop.platform.totalMemoryMb

/**
 * «Меньше нагрузки на компьютер». Фоновые анимации идут вдвое реже. «Автоматически» включает режим на слабом
 * компьютере: не больше двух ядер (на них декоративная анимация отнимает заметную долю процессора у звука и системы)
 * или до 4 ГБ памяти (с округлением: 4 ГБ Windows показывает как 3,8–4).
 */
enum class LowPowerMode(val key: String, val title: String) {
    AUTO("auto", "Автоматически"),
    ON("on", "Включено"),
    OFF("off", "Выключено");

    companion object {
        fun of(key: String?): LowPowerMode = entries.firstOrNull { it.key == key } ?: AUTO
    }
}

object LowPower {
    private const val WEAK_CORES = 2
    private const val WEAK_MEMORY_MB = 4300L

    /** Слабый ли это компьютер. Неизвестное (null) слабым не делает. */
    fun isWeak(physicalCores: Int?, logicalProcessors: Int, memoryMb: Long?): Boolean =
        logicalProcessors <= WEAK_CORES || (physicalCores != null && physicalCores <= WEAK_CORES) || (memoryMb != null && memoryMb <= WEAK_MEMORY_MB)

    val weakComputer: Boolean by lazy { isWeak(physicalCoreCount(), Runtime.getRuntime().availableProcessors(), totalMemoryMb()) }

    var mode: LowPowerMode by mutableStateOf(LowPowerMode.AUTO)

    val enabled: Boolean
        get() = when (mode) {
            LowPowerMode.ON -> true
            LowPowerMode.OFF -> false
            LowPowerMode.AUTO -> weakComputer
        }

    /** Кадров в секунду у декоративных анимаций: в окне с фокусом и без него. */
    fun motionFps(focused: Boolean, low: Boolean = enabled): Int = when {
        low -> if (focused) 15 else 5
        else -> if (focused) 30 else 8
    }
}
