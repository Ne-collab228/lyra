package com.volna.music.desktop.platform

import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg
import java.io.File

/** Ключ командной строки: запуск свёрнутым в трей, без окна (так Lyra запускает Windows при входе в систему). */
const val TRAY_KEY = "--tray"

/** Реестр текущего пользователя (HKCU). За интерфейсом, чтобы тесты работали на подделке и не трогали настоящий. */
interface UserRegistry {
    fun readString(key: String, name: String): String?
    fun readBytes(key: String, name: String): ByteArray?
    fun writeString(key: String, name: String, value: String)
    fun delete(key: String, name: String)
}

/**
 * «Запускать вместе с Windows»: запись в `HKCU\…\CurrentVersion\Run`. Появляется только когда пользователь включил
 * переключатель, убирается при выключении и при удалении программы (это делает и установщик).
 *
 * [exe] — полный путь к Lyra.exe; null (не Windows, запуск не из собранной программы) — автозапуск недоступен,
 * реестр не читается и не пишется.
 */
class Autostart(private val registry: UserRegistry, private val exe: String?) {
    val supported: Boolean get() = exe != null

    fun isEnabled(): Boolean = supported && read() != null

    /**
     * Пользователь отключил автозапуск Lyra в диспетчере задач или в параметрах Windows. Отметку Windows Lyra только
     * читает и не меняет: переключатель её не отменяет.
     */
    fun disabledByWindows(): Boolean = supported && runCatching {
        val flag = registry.readBytes(APPROVED_KEY, NAME)?.firstOrNull() ?: return false
        flag.toInt() and 1 == 1
    }.getOrDefault(false)

    /** Включить или выключить. false — записать не удалось (или автозапуск недоступен). */
    fun set(enabled: Boolean): Boolean {
        val path = exe ?: return false
        return runCatching {
            if (enabled) registry.writeString(RUN_KEY, NAME, command(path)) else if (read() != null) registry.delete(RUN_KEY, NAME)
        }.isSuccess
    }

    /**
     * Программа переехала (поставлена в другую папку): запись, ведущая в никуда, переписывается на нынешний путь.
     * Запись, ведущая на существующий файл, не трогается, отсутствующая не создаётся.
     */
    fun repair() {
        val path = exe ?: return
        val old = read() ?: return
        val target = old.removePrefix("\"").substringBefore('"')
        if (!File(target).isFile) runCatching { registry.writeString(RUN_KEY, NAME, command(path)) }
    }

    private fun read(): String? = runCatching { registry.readString(RUN_KEY, NAME) }.getOrNull()

    companion object {
        const val RUN_KEY = "Software\\Microsoft\\Windows\\CurrentVersion\\Run"
        const val APPROVED_KEY = "Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\StartupApproved\\Run"
        const val NAME = "Lyra"

        /** Путь в кавычках: в нём бывают пробелы и кириллица. */
        fun command(exe: String): String = "\"$exe\" $TRAY_KEY"
    }
}

private class WindowsUserRegistry : UserRegistry {
    private val root = WinReg.HKEY_CURRENT_USER
    override fun readString(key: String, name: String): String? =
        if (Advapi32Util.registryValueExists(root, key, name)) Advapi32Util.registryGetStringValue(root, key, name) else null
    override fun readBytes(key: String, name: String): ByteArray? =
        if (Advapi32Util.registryValueExists(root, key, name)) Advapi32Util.registryGetBinaryValue(root, key, name) else null
    override fun writeString(key: String, name: String, value: String) = Advapi32Util.registrySetStringValue(root, key, name, value)
    override fun delete(key: String, name: String) = Advapi32Util.registryDeleteValue(root, key, name)
}

/** [appPath] — свойство `jpackage.app-path`: есть только у собранной программы. */
fun createAutostart(appPath: String? = System.getProperty("jpackage.app-path")): Autostart {
    val exe = appPath?.takeIf { isWindows() && File(it).isFile && File(it).name.equals("Lyra.exe", ignoreCase = true) }
    return Autostart(WindowsUserRegistry(), exe)
}
