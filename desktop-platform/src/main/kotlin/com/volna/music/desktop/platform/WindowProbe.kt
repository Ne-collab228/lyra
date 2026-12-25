package com.volna.music.desktop.platform

import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.ptr.IntByReference

/** Число видимых окон верхнего уровня, принадлежащих процессам [pids]; -1, если проверить нельзя (не Windows или ошибка JNA). */
internal fun visibleWindowCount(pids: Set<Long>): Int {
    if (!isWindows()) return -1
    return try {
        var n = 0
        val u = User32.INSTANCE
        u.EnumWindows(WinUser.WNDENUMPROC { hwnd: WinDef.HWND, _ ->
            val pid = IntByReference()
            u.GetWindowThreadProcessId(hwnd, pid)
            if (pid.value.toLong() in pids && u.IsWindowVisible(hwnd)) n++
            true
        }, null)
        n
    } catch (_: Throwable) { -1 }
}
