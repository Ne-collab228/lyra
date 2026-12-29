package com.volna.music.desktop.platform

import com.sun.jna.Function
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.platform.win32.Guid
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import com.sun.jna.win32.StdCallLibrary

/**
 * Видно ли сейчас окно и не лимитна ли сеть: по этим признакам клип на фоне не качается и не декодируется впустую.
 * Только чтение; если узнать не удалось (или это не Windows), ответ «всё в порядке».
 */
interface ScreenState : AutoCloseable {
    /** Сеанс заблокирован (Win+L, экран входа). */
    fun sessionLocked(): Boolean

    /** Монитор погашен. */
    fun displayOff(): Boolean

    /** Окно на переднем плане (чужой программы) целиком накрывает окно [window] (HWND). */
    fun covered(window: Long): Boolean

    /** Подключение к сети лимитное, сверх лимита или в роуминге. */
    fun meteredNetwork(): Boolean
}

fun createScreenState(log: (String) -> Unit): ScreenState = if (isWindows()) WindowsScreenState(log) else AlwaysVisible

/** HWND окна для [ScreenState.covered]; 0, если получить не удалось. */
fun nativeWindowHandle(window: java.awt.Window): Long =
    if (!isWindows()) 0 else runCatching { Pointer.nativeValue(Native.getWindowPointer(window)) }.getOrDefault(0)

private object AlwaysVisible : ScreenState {
    override fun sessionLocked() = false
    override fun displayOff() = false
    override fun covered(window: Long) = false
    override fun meteredNetwork() = false
    override fun close() {}
}

internal data class Area(val left: Int, val top: Int, val right: Int, val bottom: Int)

/** [front] целиком накрывает [own]. */
internal fun covers(front: Area, own: Area): Boolean =
    front.left <= own.left && front.top <= own.top && front.right >= own.right && front.bottom >= own.bottom

/** Рабочий стол и панель задач: их окна во весь экран лежат под остальными и ничего не закрывают. */
internal fun isShellWindow(className: String) = className in setOf("Progman", "WorkerW", "Shell_TrayWnd", "Shell_SecondaryTrayWnd")

private interface WtsApi : StdCallLibrary {
    fun WTSQuerySessionInformationW(server: Pointer?, session: Int, infoClass: Int, buffer: PointerByReference, bytes: IntByReference): Boolean
    fun WTSFreeMemory(memory: Pointer)
}

private interface PowerCallback : StdCallLibrary.StdCallCallback {
    fun invoke(context: Pointer?, type: Int, setting: Pointer?): Int
}

@Structure.FieldOrder("callback", "context")
internal class PowerSubscription : Structure() {
    @JvmField var callback: StdCallLibrary.StdCallCallback? = null
    @JvmField var context: Pointer? = null
}

private interface PowerApi : StdCallLibrary {
    fun PowerSettingRegisterNotification(setting: Guid.GUID, flags: Int, recipient: PowerSubscription, handle: PointerByReference): Int
    fun PowerSettingUnregisterNotification(handle: Pointer): Int
}

private interface DwmBounds : StdCallLibrary {
    fun DwmGetWindowAttribute(hwnd: WinDef.HWND, attribute: Int, value: WinDef.RECT, size: Int): Int
}

internal class WindowsScreenState(private val log: (String) -> Unit) : ScreenState {
    private val wts by lazy { runCatching { Native.load("wtsapi32", WtsApi::class.java) }.getOrNull() }
    private val bounds by lazy { runCatching { Native.load("dwmapi", DwmBounds::class.java) }.getOrNull() }

    /** Состояние монитора из уведомления питания: 0 — выключен, 1 — включён, 2 — притушен; null — ещё не сообщали. */
    @Volatile internal var display: Int? = null
        private set

    // ссылки на колбэк и структуру держим, пока подписка жива: иначе их соберёт мусорщик
    private val callback = object : PowerCallback {
        override fun invoke(context: Pointer?, type: Int, setting: Pointer?): Int {
            // POWERBROADCAST_SETTING: GUID (16), DataLength (4), Data
            if (type == PBT_POWERSETTINGCHANGE && setting != null) runCatching { display = setting.getInt(20) }
            return 0
        }
    }
    private val subscription = PowerSubscription()
    private var power: PowerApi? = null
    private var handle: Pointer? = null

    init {
        try {
            val api = Native.load("powrprof", PowerApi::class.java)
            subscription.callback = callback
            val ref = PointerByReference()
            val result = api.PowerSettingRegisterNotification(Guid.GUID(CONSOLE_DISPLAY_STATE), DEVICE_NOTIFY_CALLBACK, subscription, ref)
            if (result == 0) { power = api; handle = ref.value } else log("экран: подписка на выключение монитора не удалась ($result)")
        } catch (e: Throwable) {
            log("экран: подписка на выключение монитора не удалась (${e.javaClass.simpleName})")
        }
    }

    override fun displayOff() = display == 0

    override fun sessionLocked() = sessionFlags() == SESSION_LOCKED

    /** Флаги текущего сеанса Windows: 0 — заблокирован, 1 — нет; null — узнать не удалось. */
    internal fun sessionFlags(): Int? = runCatching {
        val api = wts ?: return null
        val buffer = PointerByReference()
        val size = IntByReference()
        if (!api.WTSQuerySessionInformationW(null, CURRENT_SESSION, SESSION_INFO_EX, buffer, size)) return null
        val info = buffer.value
        try {
            // WTSINFOEXW: Level, выравнивание, SessionId, SessionState, SessionFlags
            if (size.value >= 20 && info.getInt(0) == 1) info.getInt(16) else null
        } finally {
            api.WTSFreeMemory(info)
        }
    }.getOrNull()

    override fun covered(window: Long): Boolean = runCatching {
        if (window == 0L) return false
        val user = User32.INSTANCE
        val front = user.GetForegroundWindow() ?: return false
        if (Pointer.nativeValue(front.pointer) == window || !user.IsWindowVisible(front)) return false
        val owner = IntByReference()
        user.GetWindowThreadProcessId(front, owner)
        // свои окна (меню в трее, диалоги) не считаются
        if (owner.value == Kernel32.INSTANCE.GetCurrentProcessId()) return false
        val name = CharArray(64)
        val length = user.GetClassName(front, name, name.size)
        if (isShellWindow(String(name, 0, length.coerceAtLeast(0)))) return false
        // прозрачные накладки поверх экрана окно не закрывают
        if (user.GetWindowLong(front, WinUser.GWL_EXSTYLE) and (WS_EX_TRANSPARENT or WS_EX_LAYERED) != 0) return false
        val cloaked = IntByReference()
        if (DwmApi.INSTANCE.DwmGetWindowAttribute(front, DWMWA_CLOAKED, cloaked, 4) == 0 && cloaked.value != 0) return false
        val own = WinDef.HWND(Pointer.createConstant(window))
        covers(area(front) ?: return false, area(own) ?: return false)
    }.getOrDefault(false)

    /** Видимые границы окна, без невидимых рамок. */
    private fun area(hwnd: WinDef.HWND): Area? {
        val r = WinDef.RECT()
        if (bounds?.DwmGetWindowAttribute(hwnd, DWMWA_EXTENDED_FRAME_BOUNDS, r, r.size()) != 0 && !User32.INSTANCE.GetWindowRect(hwnd, r)) return null
        return Area(r.left, r.top, r.right, r.bottom)
    }

    override fun meteredNetwork(): Boolean = connectionCost()?.let { it and METERED != 0 } ?: false

    /** Флаги стоимости подключения (NLM_CONNECTION_COST) от Windows; null — узнать не удалось. */
    internal fun connectionCost(): Int? = runCatching {
        val ole = Ole32.INSTANCE
        val initialized = ole.CoInitializeEx(null, Ole32.COINIT_MULTITHREADED).toInt() >= 0
        try {
            val ref = PointerByReference()
            val created = ole.CoCreateInstance(Guid.GUID(NETWORK_LIST_MANAGER), null, CLSCTX_ALL, Guid.GUID(NETWORK_COST_MANAGER), ref)
            if (created.toInt() < 0) return null
            val manager = ref.value
            val table = manager.getPointer(0)
            fun method(index: Int) = Function.getFunction(table.getPointer(index.toLong() * Native.POINTER_SIZE), Function.ALT_CONVENTION)
            try {
                val cost = IntByReference()
                // INetworkCostManager: три метода IUnknown, затем GetCost(cost, destination = null)
                if (method(3).invokeInt(arrayOf(manager, cost, null)) < 0) null else cost.value
            } finally {
                method(2).invokeInt(arrayOf(manager))
            }
        } finally {
            if (initialized) ole.CoUninitialize()
        }
    }.getOrNull()

    override fun close() {
        val h = handle ?: return
        handle = null
        runCatching { power?.PowerSettingUnregisterNotification(h) }
    }

    private companion object {
        const val CONSOLE_DISPLAY_STATE = "{6FE69556-704A-47A0-8F24-C28D936FDA47}"
        const val DEVICE_NOTIFY_CALLBACK = 2
        const val PBT_POWERSETTINGCHANGE = 0x8013
        const val CURRENT_SESSION = -1
        const val SESSION_INFO_EX = 25
        const val SESSION_LOCKED = 0
        const val WS_EX_TRANSPARENT = 0x20
        const val WS_EX_LAYERED = 0x80000
        const val DWMWA_EXTENDED_FRAME_BOUNDS = 9
        const val DWMWA_CLOAKED = 14
        const val CLSCTX_ALL = 23
        const val NETWORK_LIST_MANAGER = "{DCB00C01-570F-4A9B-8D69-199FDBA5723B}"
        const val NETWORK_COST_MANAGER = "{DCB00008-570F-4A9B-8D69-199FDBA5723B}"
        /** FIXED, VARIABLE, OVERDATALIMIT, ROAMING. */
        const val METERED = 0x2 or 0x4 or 0x10000 or 0x40000
    }
}
