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
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

internal interface Combase : Library {
    fun RoInitialize(initType: Int): Int
    fun RoGetActivationFactory(classId: Pointer?, iid: Guid.GUID, factory: PointerByReference): Int
    fun WindowsCreateString(src: WString, length: Int, hstring: PointerByReference): Int
    fun WindowsDeleteString(hstring: Pointer?): Int
}

internal interface Shlwapi : Library { fun SHCreateMemStream(init: ByteArray, size: Int): Pointer? }
internal interface Shcore : Library { fun CreateRandomAccessStreamOverStream(stream: Pointer, options: Int, iid: Guid.GUID, out: PointerByReference): Int }

private interface UnknownCb : Callback { fun invoke(self: Pointer, riid: Pointer, ppv: Pointer): Int }
private interface RefCb : Callback { fun invoke(self: Pointer): Int }
private interface InvokeCb : Callback { fun invoke(self: Pointer, sender: Pointer?, args: Pointer?): Int }

/** Подключённая системная панель. Любой вызов может бросить исключение; [close] убирает трек из панели и освобождает всё. */
internal interface SmtcPanel : AutoCloseable {
    /** Заменить всё показанное одним обновлением. Без [cover] прежняя обложка не остаётся; сбой обложки не мешает остальному. */
    fun show(now: NowPlaying, cover: ByteArray?)
    fun status(playing: Boolean)
    fun clear()
}

/**
 * Системная панель мультимедиа (SMTC): очередь обновлений, переподключение после ошибок и загрузка обложки.
 * Всё выполняется в отдельном потоке; после ошибки панель закрывается (старый трек в ней не остаётся) и открывается
 * заново с растущей паузой, не больше [retryDelaysMs].size раз подряд. Таймлайн не показывается.
 */
internal class WinRtSmtc(
    private val log: (String) -> Unit,
    /** Описатель окна процесса; по умолчанию — первое видимое окно верхнего уровня текущего процесса. */
    windowHandle: () -> Long? = ::findOwnWindow,
    private val loadCover: (String) -> ByteArray? = ::fetchCover,
    private val retryDelaysMs: List<Long> = listOf(2_000, 4_000, 8_000, 16_000, 32_000),
    private val windowWaitMs: Long = 2_000,
    openPanel: (((MediaCommand) -> Unit) -> SmtcPanel?)? = null,
) : Smtc {
    override var onCommand: (MediaCommand) -> Unit = {}

    private val open: ((MediaCommand) -> Unit) -> SmtcPanel? = openPanel ?: WinRtPanels(log, windowHandle)::open
    private val worker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "lyra-smtc").apply { isDaemon = true } }
    private val coverWorker = Executors.newSingleThreadExecutor { r -> Thread(r, "lyra-smtc-cover").apply { isDaemon = true } }

    // всё ниже трогается только из потока worker
    private var latest: NowPlaying? = null
    private var panel: SmtcPanel? = null
    private var shownKey: List<Any?>? = null
    private var failures = 0
    private var gaveUp = false
    private var retry: ScheduledFuture<*>? = null
    private var coverUrl: String? = null
    private var cover: ByteArray? = null
    private var coverTries = 0
    private var coverLoading = false

    override fun publish(now: NowPlaying?) {
        worker.execute {
            latest = now
            refresh()
        }
    }

    private fun refresh() {
        if (gaveUp || retry?.isDone == false) return
        try {
            apply(latest)
        } catch (t: Throwable) {
            fail("${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun apply(now: NowPlaying?) {
        if (now == null) {
            panel?.clear()
            shownKey = null
            return
        }
        wantCover(now.coverUrl)
        val p = panel ?: open { onCommand(it) }?.also { panel = it }
        if (p == null) { later(windowWaitMs); return } // окно ещё не создано
        val key = listOf(now.title, now.artist, now.album, now.isPlaying, now.canNext, now.canPrevious, coverUrl, cover != null)
        if (key != shownKey) {
            p.show(now, cover)
            shownKey = key
        }
        p.status(now.isPlaying)
        failures = 0
    }

    private fun wantCover(url: String?) {
        if (url != coverUrl) { coverUrl = url; cover = null; coverTries = 0; coverLoading = false }
        if (url.isNullOrBlank() || cover != null || coverLoading || coverTries >= COVER_TRIES) return
        coverLoading = true
        coverTries++
        coverWorker.execute {
            // адрес в журнал не пишется, поэтому от ошибки берём только тип
            val bytes = try { loadCover(url) } catch (t: Throwable) { log("SMTC: обложка не загрузилась (${t.javaClass.simpleName})"); null }
            runCatching {
                worker.execute {
                    if (url != coverUrl) return@execute // трек уже сменился
                    coverLoading = false
                    if (bytes != null && bytes.isNotEmpty()) { cover = bytes; refresh() }
                }
            }
        }
    }

    private fun fail(why: String) {
        runCatching { panel?.close() }
        panel = null
        shownKey = null
        if (failures >= retryDelaysMs.size) {
            gaveUp = true
            log("SMTC отключён после повторных ошибок ($why)")
            return
        }
        if (failures == 0) log("SMTC: ошибка ($why), подключаюсь заново")
        later(retryDelaysMs[failures++])
    }

    private fun later(ms: Long) {
        retry?.cancel(false)
        retry = worker.schedule({ retry = null; refresh() }, ms, TimeUnit.MILLISECONDS)
    }

    /** Для тестов: дождаться обработки всего, что уже поставлено в очередь. */
    internal fun await() { worker.submit {}.get(10, TimeUnit.SECONDS) }

    override fun close() {
        worker.execute {
            retry?.cancel(false)
            runCatching { panel?.close() }
            panel = null
            gaveUp = true
        }
        worker.shutdown()
        coverWorker.shutdownNow()
    }

    companion object {
        internal const val COVER_TRIES = 3
        internal const val COVER_LIMIT = 5 * 1024 * 1024
        internal const val RO_INIT_MULTITHREADED = 1
        internal const val RPC_E_CHANGED_MODE = 0x80010106.toInt()
        internal const val E_NOINTERFACE = 0x80004002.toInt()
        internal const val STATUS_CLOSED = 0
        internal const val STATUS_PLAYING = 3
        internal const val STATUS_PAUSED = 4
        internal const val TYPE_MUSIC = 1
        internal const val IID_UNKNOWN = "{00000000-0000-0000-C000-000000000046}"
        internal const val IID_AGILE = "{94ea2b94-e9cc-49e0-c0ff-ee64ca8f5b90}"
        internal const val IID_INTEROP = "{ddb0472d-c911-4a1f-86d9-dc3d71a95f5a}"
        internal const val IID_SMTC = "{99fa3ff4-1742-42a6-902e-087d41f965ec}"
        internal const val IID_ARGS = "b7f47116-a56f-4dc8-9e11-92031f4a87c2"
        internal const val IID_MUSIC2 = "{00368462-97d3-44b9-b00f-008afcefaf18}"
        internal const val IID_STREAM_REFERENCE_STATICS = "{857309dc-3fbf-4e7d-986f-ef3b1a07a964}"
        internal const val IID_RANDOM_ACCESS_STREAM = "{905a0fe1-bc53-11df-8c49-001e4fc686da}"

        internal val combase: Combase by lazy { Native.load("combase", Combase::class.java) }
        internal val shlwapi: Shlwapi by lazy { Native.load("shlwapi", Shlwapi::class.java) }
        internal val shcore: Shcore by lazy { Native.load("shcore", Shcore::class.java) }

        /** Обложки Google приходят и мелкими (для списков), панели нужна крупная. */
        internal fun largeCoverUrl(url: String): String =
            if ("googleusercontent.com" in url || "ggpht.com" in url) url.replace(Regex("=w\\d+-h\\d+"), "=w544-h544") else url

        /** Картинка по адресу http(s), file или по пути к файлу. */
        internal fun fetchCover(url: String): ByteArray? {
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                val file = if (url.startsWith("file:")) java.io.File(URI(url)) else java.io.File(url)
                return if (file.isFile) file.inputStream().use(::readLimited) else null
            }
            val c = URI(largeCoverUrl(url)).toURL().openConnection() as HttpURLConnection
            c.connectTimeout = 10_000
            c.readTimeout = 10_000
            return try {
                if (c.responseCode != 200) null else c.inputStream.use(::readLimited)
            } finally { c.disconnect() }
        }

        internal fun readLimited(input: InputStream): ByteArray? {
            val out = ByteArrayOutputStream()
            val chunk = ByteArray(32 * 1024)
            while (true) {
                val n = input.read(chunk)
                if (n < 0) return out.toByteArray()
                if (out.size() + n > COVER_LIMIT) return null
                out.write(chunk, 0, n)
            }
        }

        internal fun hr(what: String, code: Int) { if (code < 0) throw IllegalStateException("$what: HRESULT 0x${Integer.toHexString(code)}") }

        internal fun release(obj: Pointer?) { if (obj != null) vcall(obj, 2) }

        /** Для пустой строки Windows законно отдаёт нулевой HSTRING, поэтому указатель может быть null. */
        internal fun withHstring(text: String, block: (Pointer?) -> Unit) {
            val h = PointerByReference()
            hr("WindowsCreateString", combase.WindowsCreateString(WString(text), text.length, h))
            val value: Pointer? = h.value
            try { block(value) } finally { combase.WindowsDeleteString(value) }
        }

        internal fun factory(className: String, iid: String): Pointer {
            val out = PointerByReference()
            withHstring(className) { hr("RoGetActivationFactory", combase.RoGetActivationFactory(it, Guid.GUID(iid), out)) }
            return out.value
        }

        internal fun buttonToCommand(b: Int): MediaCommand? = when (b) {
            0 -> MediaCommand.PLAY; 1 -> MediaCommand.PAUSE; 2 -> MediaCommand.STOP; 6 -> MediaCommand.NEXT; 7 -> MediaCommand.PREVIOUS
            else -> null
        }

        /** Вызов метода COM-объекта по номеру в таблице виртуальных методов. */
        fun vcall(obj: Pointer, index: Int, vararg args: Any?): Int {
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

/** Прямые вызовы WinRT по таблицам виртуальных методов. Вызывается только из потока [WinRtSmtc]. */
private class WinRtPanels(private val log: (String) -> Unit, private val windowHandle: () -> Long?) {
    private var initialized = false
    private var hwnd: Long? = null
    private var coverFailureLogged = false

    // делегаты ButtonPressed живут до конца процесса: система может держать ссылку и после отписки
    private val keepAlive = ArrayList<Any>()
    private val refs = AtomicInteger(1)

    fun open(onCommand: (MediaCommand) -> Unit): SmtcPanel? = with(WinRtSmtc) {
        if (!initialized) {
            val r = combase.RoInitialize(RO_INIT_MULTITHREADED)
            if (r < 0 && r != RPC_E_CHANGED_MODE) throw IllegalStateException("RoInitialize 0x${Integer.toHexString(r)}")
            initialized = true
        }
        // окно, найденное раньше, годится и после сворачивания в трей
        val window = hwnd?.takeIf { User32.INSTANCE.IsWindow(WinDef.HWND(Pointer.createConstant(it))) } ?: windowHandle() ?: return null
        val factory = factory("Windows.Media.SystemMediaTransportControls", IID_INTEROP)
        val out = PointerByReference()
        try {
            hr("GetForWindow", vcall(factory, 6, Pointer.createConstant(window), Guid.GUID(IID_SMTC), out))
        } finally { release(factory) }
        val panel = Panel(out.value)
        try {
            panel.connect(onCommand)
        } catch (t: Throwable) {
            runCatching { panel.close() }
            throw t
        }
        hwnd = window
        log("SMTC: панель подключена к окну процесса")
        panel
    }

    private inner class Panel(private val smtc: Pointer) : SmtcPanel {
        private var updater: Pointer? = null
        private var token: Long? = null

        fun connect(onCommand: (MediaCommand) -> Unit) = with(WinRtSmtc) {
            val u = PointerByReference(); hr("get_DisplayUpdater", vcall(smtc, 8, u)); updater = u.value
            token = subscribe(smtc, onCommand)
        }

        override fun show(now: NowPlaying, cover: ByteArray?) = with(WinRtSmtc) {
            val u = updater!!
            hr("put_IsEnabled", vcall(smtc, 11, 1))
            hr("ClearAll", vcall(u, 16)) // чтобы не остались обложка и альбом прошлого трека
            hr("put_Type", vcall(u, 7, TYPE_MUSIC))
            // MusicProperties отдаётся только после установки Type = Music (иначе HRESULT 0x80070032)
            val m = PointerByReference(); hr("get_MusicProperties", vcall(u, 12, m))
            try {
                withHstring(now.title) { hr("put_Title", vcall(m.value, 7, it)) }
                withHstring(now.artist) { hr("put_Artist", vcall(m.value, 11, it)) }
                val m2 = PointerByReference()
                hr("IMusicDisplayProperties2", vcall(m.value, 0, Guid.GUID(IID_MUSIC2), m2))
                try {
                    withHstring(now.album.orEmpty()) { hr("put_AlbumTitle", vcall(m2.value, 7, it)) }
                } finally { release(m2.value) }
            } finally { release(m.value) }
            if (cover != null) {
                try {
                    putThumbnail(u, cover)
                } catch (t: Throwable) {
                    if (!coverFailureLogged) log("SMTC: обложка не показана (${t.javaClass.simpleName}: ${t.message})")
                    coverFailureLogged = true
                }
            }
            hr("put_IsPlayEnabled", vcall(smtc, 13, 1))
            hr("put_IsPauseEnabled", vcall(smtc, 17, 1))
            hr("put_IsStopEnabled", vcall(smtc, 15, 1))
            hr("put_IsNextEnabled", vcall(smtc, 27, if (now.canNext) 1 else 0))
            hr("put_IsPreviousEnabled", vcall(smtc, 25, if (now.canPrevious) 1 else 0))
            hr("Update", vcall(u, 17))
        }

        /** Байты картинки -> IStream -> IRandomAccessStream -> RandomAccessStreamReference; свои ссылки сразу отпускаются. */
        private fun putThumbnail(u: Pointer, bytes: ByteArray) = with(WinRtSmtc) {
            val stream = shlwapi.SHCreateMemStream(bytes, bytes.size) ?: throw IllegalStateException("SHCreateMemStream")
            try {
                val random = PointerByReference()
                hr("CreateRandomAccessStreamOverStream", shcore.CreateRandomAccessStreamOverStream(stream, 0, Guid.GUID(IID_RANDOM_ACCESS_STREAM), random))
                try {
                    val statics = factory("Windows.Storage.Streams.RandomAccessStreamReference", IID_STREAM_REFERENCE_STATICS)
                    try {
                        val ref = PointerByReference(); hr("CreateFromStream", vcall(statics, 8, random.value, ref))
                        try { hr("put_Thumbnail", vcall(u, 11, ref.value)) } finally { release(ref.value) }
                    } finally { release(statics) }
                } finally { release(random.value) }
            } finally { release(stream) }
        }

        override fun status(playing: Boolean) = with(WinRtSmtc) { hr("put_PlaybackStatus", vcall(smtc, 7, if (playing) STATUS_PLAYING else STATUS_PAUSED)) }

        override fun clear() = with(WinRtSmtc) {
            hr("put_PlaybackStatus", vcall(smtc, 7, STATUS_CLOSED))
            updater?.let { hr("ClearAll", vcall(it, 16)); hr("Update", vcall(it, 17)) }
            Unit
        }

        override fun close() {
            with(WinRtSmtc) {
                // каждый шаг отдельно: панель могла сломаться на любом вызове
                runCatching { clear() }
                runCatching { vcall(smtc, 11, 0) }
                runCatching { token?.let { vcall(smtc, 33, it) } }
                runCatching { release(updater) }
                runCatching { release(smtc) }
                updater = null
                token = null
            }
        }
    }

    /** add_ButtonPressed с COM-объектом, собранным вручную: указатель на таблицу методов + счётчик ссылок. */
    private fun subscribe(s: Pointer, onCommand: (MediaCommand) -> Unit): Long = with(WinRtSmtc) {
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
        keepAlive.add(obj)
        val token = LongByReference()
        hr("add_ButtonPressed", vcall(s, 32, obj, token))
        token.value
    }
}
