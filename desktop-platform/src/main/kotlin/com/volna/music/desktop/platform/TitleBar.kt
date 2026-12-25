package com.volna.music.desktop.platform

import com.sun.jna.Native
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinNT
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary

/** Нужные функции dwmapi.dll (в jna-platform их нет). Результат — HRESULT, 0 означает успех. */
internal interface DwmApi : StdCallLibrary {
    fun DwmSetWindowAttribute(hwnd: WinDef.HWND, attribute: Int, value: IntByReference, size: Int): Int
    fun DwmGetWindowAttribute(hwnd: WinDef.HWND, attribute: Int, value: IntByReference, size: Int): Int

    companion object {
        val INSTANCE: DwmApi by lazy { Native.load("dwmapi", DwmApi::class.java) }
    }
}

/** RtlGetVersion называет настоящую сборку Windows: os.version у Java даёт только «10.0», а GetVersionEx зависит от манифеста. */
internal interface NtVersion : StdCallLibrary {
    fun RtlGetVersion(info: WinNT.OSVERSIONINFO): Int
}

/** Номер сборки Windows; 0, если узнать не удалось. */
internal val windowsBuild: Int by lazy {
    runCatching {
        val info = WinNT.OSVERSIONINFO()
        if (Native.load("ntdll", NtVersion::class.java).RtlGetVersion(info) == 0) info.dwBuildNumber.toInt() else 0
    }.getOrDefault(0)
}

/** Windows 10 (сборки ниже 22000) часто не перерисовывает рамку после смены атрибута до смены фокуса. */
internal fun needsFrameRefresh(build: Int): Boolean = build in 1 until 22000

/** SWP_NOSIZE | SWP_NOMOVE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED */
private const val REFRESH_FRAME = 0x37

internal const val DWMWA_USE_IMMERSIVE_DARK_MODE = 20
internal const val DWMWA_BORDER_COLOR = 34
internal const val DWMWA_CAPTION_COLOR = 35

/** 0xAARRGGBB -> COLORREF 0x00BBGGRR. */
internal fun colorRef(argb: Int): Int = ((argb and 0xFF) shl 16) or (argb and 0xFF00) or ((argb ushr 16) and 0xFF)

/** true, если Windows приняла тёмный/светлый режим. Цвета полосы и каймы есть только в Windows 11, в Windows 10 эти вызовы просто вернут ошибку. */
internal fun applyTitleBar(hwnd: WinDef.HWND, dark: Boolean, backgroundArgb: Int): Boolean {
    val dwm = DwmApi.INSTANCE
    fun set(attribute: Int, value: Int) = dwm.DwmSetWindowAttribute(hwnd, attribute, IntByReference(value), 4) == 0
    val accepted = set(DWMWA_USE_IMMERSIVE_DARK_MODE, if (dark) 1 else 0)
    set(DWMWA_CAPTION_COLOR, colorRef(backgroundArgb))
    set(DWMWA_BORDER_COLOR, colorRef(backgroundArgb))
    if (accepted && needsFrameRefresh(windowsBuild)) User32.INSTANCE.SetWindowPos(hwnd, null, 0, 0, 0, 0, REFRESH_FRAME)
    return accepted
}
