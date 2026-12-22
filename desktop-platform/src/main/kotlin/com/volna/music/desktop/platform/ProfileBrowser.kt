package com.volna.music.desktop.platform

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * Состояние браузера определяется по его профилю, а не по запущенному нами процессу: Edge на Windows может сразу
 * перезапустить сам себя (compat layer relaunch и т. п.), и настоящий браузер живёт под другим PID.
 * Windows: файл `lockfile` в профиле и скрытое окно `Chrome_MessageWindow`, заголовок которого равен пути профиля.
 * Linux (тесты): ссылка `SingletonLock` вида `хост-pid`. Чужие процессы браузера не затрагиваются.
 */
internal class ProfileBrowser(private val profileDir: Path) {
    /** PID главного процесса браузера, открывшего этот профиль; null, если такого нет. */
    fun pid(): Long? = if (isWindows()) messageWindowPid() else
        runCatching { Files.readSymbolicLink(profileDir.resolve("SingletonLock")).toString().substringAfterLast('-').toLong() }
            .getOrNull()?.takeIf { pid -> ProcessHandle.of(pid).map { it.isAlive }.orElse(false) }

    /** Профиль занят браузером. */
    fun inUse(): Boolean =
        if (isWindows()) Files.exists(profileDir.resolve("lockfile"), LinkOption.NOFOLLOW_LINKS) || pid() != null else pid() != null

    /** Главный процесс профиля и его потомки. */
    fun processes(): List<ProcessHandle> {
        val main = pid()?.let { ProcessHandle.of(it).orElse(null) } ?: return emptyList()
        return listOf(main) + main.descendants().toList()
    }

    /** Просит закрыться так же, как пользователь: WM_CLOSE всем видимым окнам (Linux: SIGTERM). Cookie успевают записаться. */
    fun requestClose() {
        if (!isWindows()) { processes().firstOrNull()?.destroy(); return }
        val pids = processes().map { it.pid() }.toSet()
        runCatching {
            val u = User32.INSTANCE
            u.EnumWindows(WinUser.WNDENUMPROC { hwnd: WinDef.HWND, _ ->
                val pid = IntByReference()
                u.GetWindowThreadProcessId(hwnd, pid)
                if (pid.value.toLong() in pids && u.IsWindowVisible(hwnd)) u.PostMessage(hwnd, WM_CLOSE, WinDef.WPARAM(0), WinDef.LPARAM(0))
                true
            }, null)
        }
    }

    private fun messageWindowPid(): Long? = runCatching {
        val u = User32.INSTANCE
        val messageOnly = WinDef.HWND(Pointer.createConstant(-3L))
        var hwnd = u.FindWindowEx(messageOnly, null, "Chrome_MessageWindow", null)
        val title = CharArray(2048)
        while (hwnd != null) {
            val n = u.GetWindowText(hwnd, title, title.size)
            if (n > 0 && samePath(String(title, 0, n))) {
                val pid = IntByReference()
                u.GetWindowThreadProcessId(hwnd, pid)
                return@runCatching pid.value.toLong()
            }
            hwnd = u.FindWindowEx(messageOnly, hwnd, "Chrome_MessageWindow", null)
        }
        null
    }.getOrNull()

    private fun samePath(other: String): Boolean =
        other.trimEnd('\\').equals(profileDir.toString().trimEnd('\\'), ignoreCase = true) ||
            runCatching { Files.isSameFile(Path.of(other), profileDir) }.getOrDefault(false)

    private companion object { const val WM_CLOSE = 0x0010 }
}

private interface Shell32Admin : StdCallLibrary { fun IsUserAnAdmin(): Boolean }

/** Запущены ли мы с повышенными правами (только для журнала). */
internal fun isElevated(): Boolean =
    isWindows() && runCatching { Native.load("shell32", Shell32Admin::class.java).IsUserAnAdmin() }.getOrDefault(false)

/** Версия Edge/Chrome по имени папки рядом с исполняемым файлом. */
internal fun browserVersion(exe: Path): String = runCatching {
    Files.list(exe.parent).use { s ->
        s.map { it.fileName.toString() }.filter { it.matches(Regex("\\d+(\\.\\d+){3}")) }.sorted().toList().lastOrNull()
    }
}.getOrNull() ?: "?"
