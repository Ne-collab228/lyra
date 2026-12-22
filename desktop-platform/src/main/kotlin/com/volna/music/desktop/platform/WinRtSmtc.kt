package com.volna.music.desktop.platform

import com.sun.jna.Callback
import com.sun.jna.CallbackReference
import com.sun.jna.Function
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.platform.win32.Guid
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.LongByReference
import com.sun.jna.ptr.PointerByReference
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

private interface Combase : Library {
    fun RoInitialize(initType: Int): Int
    fun RoGetActivationFactory(classId: Pointer, iid: Guid.GUID, factory: PointerByReference): Int
    fun WindowsCreateString(src: WString, length: Int, hstring: PointerByReference): Int
    fun WindowsDeleteString(hstring: Pointer?): Int
}

private interface UnknownCb : Callback { fun invoke(self: Pointer, riid: Pointer, ppv: Pointer): Int }
private interface RefCb : Callback { fun invoke(self: Pointer): Int }
private interface InvokeCb : Callback { fun invoke(self: Pointer, sender: Pointer?, args: Pointer?): Int }

/**
 * Системная панель мультимедиа (SMTC) прямыми вызовами WinRT из собственного процесса: ISystemMediaTransportControlsInterop.GetForWindow
 * с описателем главного окна. Вызовы идут по таблицам виртуальных методов через JNA, всё выполняется в отдельном потоке (MTA).
 * Любая ошибка (HRESULT, исключение JNA) отключает панель, медиа-клавиши и приложение продолжают работать.
 * Не показывается: обложка и таймлайн (для них нужны дополнительные фабрики WinRT).
 */
internal class WinRtSmtc(
    private val log: (String) -> Unit,
    /** Описатель окна процесса; по умолчанию — первое видимое окно верхнего уровня текущего процесса. */
    private val windowHandle: () -> Long? = ::findOwnWindow,
) : Smtc {
    override var onCommand: (MediaCommand) -> Unit = {}

    private val combase: Combase = Native.load("combase", Combase::class.java)
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "lyra-smtc").apply { isDaemon = true } }

    // всё ниже трогается только из потока worker
    private var initialized = false
    private var failed = false
    private var smtc: Pointer? = null
    private var updater: Pointer? = null
    private var lastKey: String? = null
    private var nextAttemptAt = 0L

    // делегат ButtonPressed: объекты должны жить, пока подписка активна
    private var delegateMemory: Memory? = null
    private val keepAlive = ArrayList<Any>()
    private val refs = AtomicInteger(1)

    override fun publish(now: NowPlaying?) {
        worker.execute {
            try { apply(now) } catch (t: Throwable) { disable("${t.javaClass.simpleName}: ${t.message}") }
        }
    }

    private fun apply(now: NowPlaying?) {
        if (failed) return
        if (smtc == null) {
            if (now == null) return
            if (System.currentTimeMillis() < nextAttemptAt) return
            if (!setup()) return
        }
        val s = smtc!!
        if (now == null) {
            hr("put_PlaybackStatus", vcall(s, 7, STATUS_CLOSED))
            hr("ClearAll", vcall(updater!!, 16))
            hr("Update", vcall(updater!!, 17))
            lastKey = null
            return
        }
        val key = listOf(now.title, now.artist, now.album, now.isPlaying, now.canNext, now.canPrevious).joinToString("\u0001")
        if (key != lastKey) {
            hr("put_IsEnabled", vcall(s, 11, 1))
            hr("put_Type", vcall(updater!!, 7, TYPE_MUSIC))
            // MusicProperties отдаётся только после установки Type = Music (иначе HRESULT 0x80070032)
            val m = PointerByReference(); hr("get_MusicProperties", vcall(updater!!, 12, m))
            try {
                withHstring(now.title) { hr("put_Title", vcall(m.value, 7, it)) }
                val artist = if (now.album.isNullOrBlank()) now.artist else "${now.artist} — ${now.album}"
                withHstring(artist) { hr("put_Artist", vcall(m.value, 11, it)) }
            } finally { vcall(m.value, 2) }
            hr("put_IsPlayEnabled", vcall(s, 13, 1))
            hr("put_IsPauseEnabled", vcall(s, 17, 1))
            hr("put_IsStopEnabled", vcall(s, 15, 1))
            hr("put_IsNextEnabled", vcall(s, 27, if (now.canNext) 1 else 0))
            hr("put_IsPreviousEnabled", vcall(s, 25, if (now.canPrevious) 1 else 0))
            hr("Update", vcall(updater!!, 17))
            lastKey = key
        }
        hr("put_PlaybackStatus", vcall(s, 7, if (now.isPlaying) STATUS_PLAYING else STATUS_PAUSED))
    }

    private fun setup(): Boolean {
        if (!initialized) {
            val r = combase.RoInitialize(RO_INIT_MULTITHREADED)
            if (r < 0 && r != RPC_E_CHANGED_MODE) throw IllegalStateException("RoInitialize 0x${Integer.toHexString(r)}")
            initialized = true
        }
        val hwnd = windowHandle()
        if (hwnd == null) { nextAttemptAt = System.currentTimeMillis() + 2000; return false } // окно ещё не создано
        val factory = PointerByReference()
        withHstring("Windows.Media.SystemMediaTransportControls") { cls ->
            hr("RoGetActivationFactory", combase.RoGetActivationFactory(cls, Guid.GUID(IID_INTEROP), factory))
        }
        val out = PointerByReference()
        try {
            hr("GetForWindow", vcall(factory.value, 6, Pointer.createConstant(hwnd), Guid.GUID(IID_SMTC), out))
        } finally { vcall(factory.value, 2) }
        val s = out.value
        smtc = s
        val u = PointerByReference(); hr("get_DisplayUpdater", vcall(s, 8, u)); updater = u.value
        subscribe(s)
        log("SMTC: панель подключена к окну процесса")
        return true
    }

    /** add_ButtonPressed с COM-объектом, собранным вручную: указатель на таблицу методов + счётчик ссылок. */
    private fun subscribe(s: Pointer) {
        val ids = listOf(IID_UNKNOWN, IID_AGILE, delegateIid()).map { guidBytes(it) }
        val qi = object : UnknownCb {
            override fun invoke(self: Pointer, riid: Pointer, ppv: Pointer): Int {
                val want = riid.getByteArray(0, 16)
                if (ids.any { it.contentEquals(want) }) { ppv.setPointer(0, self); refs.incrementAndGet(); return 0 }
                ppv.setPointer(0, Pointer.NULL); return E_NOINTERFACE
            }
        }
        val addRef = object : RefCb { override fun invoke(self: Pointer): Int = refs.incrementAndGet() }
        val release = object : RefCb { override fun invoke(self: Pointer): Int = refs.decrementAndGet() }
        val invoke = object : InvokeCb {
            override fun invoke(self: Pointer, sender: Pointer?, args: Pointer?): Int {
                try {
                    if (args != null) {
                        val b = IntByReference()
                        if (vcall(args, 6, b) >= 0) buttonToCommand(b.value)?.let { onCommand(it) }
                    }
                } catch (_: Throwable) { /* исключение не должно пересечь границу native */ }
                return 0
            }
        }
        keepAlive.addAll(listOf(qi, addRef, release, invoke))
        val vtbl = Memory(4L * 8)
        listOf(qi, addRef, release, invoke).forEachIndexed { i, cb -> vtbl.setPointer(i * 8L, CallbackReference.getFunctionPointer(cb as Callback)) }
        val obj = Memory(8)
        obj.setPointer(0, vtbl)
        delegateMemory = obj; keepAlive.add(vtbl)
        val token = LongByReference()
        hr("add_ButtonPressed", vcall(s, 32, obj, token))
    }

    private fun disable(why: String) {
        if (!failed) log("SMTC отключён ($why)")
        failed = true
    }

    private fun hr(what: String, code: Int) { if (code < 0) throw IllegalStateException("$what: HRESULT 0x${Integer.toHexString(code)}") }

    private fun withHstring(text: String, block: (Pointer) -> Unit) {
        val h = PointerByReference()
        hr("WindowsCreateString", combase.WindowsCreateString(WString(text), text.length, h))
        try { block(h.value) } finally { combase.WindowsDeleteString(h.value) }
    }

    override fun close() {
        worker.execute {
            // панель закрывается, подписка снимается вместе с процессом; вызовы после ошибки не делаем
            if (!failed) runCatching { smtc?.let { vcall(it, 7, STATUS_CLOSED) } }
        }
        worker.shutdown()
    }

    companion object {
        private const val RO_INIT_MULTITHREADED = 1
        private const val RPC_E_CHANGED_MODE = 0x80010106.toInt()
        private const val E_NOINTERFACE = 0x80004002.toInt()
        private const val STATUS_CLOSED = 0
        private const val STATUS_PLAYING = 3
        private const val STATUS_PAUSED = 4
        private const val TYPE_MUSIC = 1
        private const val IID_UNKNOWN = "{00000000-0000-0000-C000-000000000046}"
        private const val IID_AGILE = "{94ea2b94-e9cc-49e0-c0ff-ee64ca8f5b90}"
        private const val IID_INTEROP = "{ddb0472d-c911-4a1f-86d9-dc3d71a95f5a}"
        private const val IID_SMTC = "{99fa3ff4-1742-42a6-902e-087d41f965ec}"
        private const val IID_ARGS = "b7f47116-a56f-4dc8-9e11-92031f4a87c2"

        internal fun buttonToCommand(b: Int): MediaCommand? = when (b) {
            0 -> MediaCommand.PLAY; 1 -> MediaCommand.PAUSE; 2 -> MediaCommand.STOP; 6 -> MediaCommand.NEXT; 7 -> MediaCommand.PREVIOUS
            else -> null
        }

        /** Вызов метода COM-объекта по номеру в таблице виртуальных методов. */
        private fun vcall(obj: Pointer, index: Int, vararg args: Any?): Int {
            val fn = Function.getFunction(obj.getPointer(0).getPointer(index * 8L))
            return fn.invokeInt(arrayOf<Any?>(obj, *args))
        }

        /** IID TypedEventHandler<SystemMediaTransportControls, ...ButtonPressedEventArgs>: UUID v5 от подписи pinterface. */
        internal fun delegateIid(): String {
            val ns = UUID.fromString("11f47ad5-7b73-42c0-abae-878b1e16adee")
            val sig = "pinterface({9de1c534-6ae1-11e0-84e1-18a905bcc53f};rc(Windows.Media.SystemMediaTransportControls;{99fa3ff4-1742-42a6-902e-087d41f965ec});" +
                "rc(Windows.Media.SystemMediaTransportControlsButtonPressedEventArgs;{$IID_ARGS}))"
            val md = MessageDigest.getInstance("SHA-1")
            md.update(ByteBuffer.allocate(16).putLong(ns.mostSignificantBits).putLong(ns.leastSignificantBits).array())
            md.update(sig.toByteArray(Charsets.UTF_8))
            val h = md.digest().copyOf(16)
            h[6] = ((h[6].toInt() and 0x0f) or 0x50).toByte()
            h[8] = ((h[8].toInt() and 0x3f) or 0x80).toByte()
            val bb = ByteBuffer.wrap(h)
            return "{" + UUID(bb.long, bb.long) + "}"
        }

        /** Представление GUID в памяти: Data1/2/3 little-endian, Data4 как есть. */
        internal fun guidBytes(s: String): ByteArray {
            val u = UUID.fromString(s.trim('{', '}'))
            val msb = u.mostSignificantBits
            val b = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            b.putInt((msb ushr 32).toInt()); b.putShort((msb ushr 16).toShort()); b.putShort(msb.toShort())
            b.order(ByteOrder.BIG_ENDIAN).putLong(u.leastSignificantBits)
            return b.array()
        }

        /** Первое видимое окно верхнего уровня без владельца с непустым заголовком среди окон этого процесса. */
        internal fun findOwnWindow(): Long? {
            val pid = Kernel32.INSTANCE.GetCurrentProcessId()
            var found: Long? = null
            val u = User32.INSTANCE
            u.EnumWindows(WinUser.WNDENUMPROC { hwnd: WinDef.HWND, _ ->
                val p = IntByReference()
                u.GetWindowThreadProcessId(hwnd, p)
                if (found == null && p.value == pid && u.IsWindowVisible(hwnd) && u.GetWindow(hwnd, WinDef.DWORD(WinUser.GW_OWNER.toLong())) == null) {
                    val buf = CharArray(256)
                    if (u.GetWindowText(hwnd, buf, 256) > 0) found = Pointer.nativeValue(hwnd.pointer)
                }
                found == null
            }, null)
            return found
        }
    }
}
