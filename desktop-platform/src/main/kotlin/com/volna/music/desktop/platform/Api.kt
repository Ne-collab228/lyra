package com.volna.music.desktop.platform

import kotlinx.coroutines.flow.SharedFlow
import java.nio.file.Path

sealed interface LoginStatus {
    data object OpeningBrowser : LoginStatus
    data object WaitingForUser : LoginStatus
    data object ReadingSession : LoginStatus
}

sealed interface LoginResult {
    /** Cookie header for music.youtube.com in the form the Android AuthRepository stores. */
    class Success(val cookieHeader: String) : LoginResult
    data object Cancelled : LoginResult
    data class Failed(val reason: String, /** Russian, for the user */ val userMessage: String) : LoginResult
}

interface GoogleLogin { suspend fun login(onStatus: (LoginStatus) -> Unit): LoginResult }

/** Encrypted for the current Windows user (DPAPI). */
interface SecretStore { fun load(name: String): ByteArray?; fun save(name: String, value: ByteArray); fun delete(name: String) }

data class NowPlaying(
    val title: String, val artist: String, val album: String?, val coverUrl: String?,
    val isPlaying: Boolean, val positionMs: Long, val durationMs: Long?, val canNext: Boolean, val canPrevious: Boolean,
)

enum class MediaCommand { PLAY, PAUSE, TOGGLE, NEXT, PREVIOUS, STOP }

/** Windows media flyout, lock screen and hardware media keys. */
interface MediaControls : AutoCloseable { val commands: SharedFlow<MediaCommand>; fun update(now: NowPlaying?) }

/** Second start brings the first window to front. */
interface SingleInstance : AutoCloseable {
    val isPrimary: Boolean
    fun onActivate(block: () -> Unit)
    /** Вызывается, когда другой процесс (`Lyra.exe --quit`, установщик) просит завершить работающую копию с проверкой токена. Поток слушателя, не UI. */
    fun onExitRequest(block: () -> Unit)
}

/** Вход и сохранённый после него профиль браузера. */
class BrowserSession(val login: GoogleLogin, val kept: KeptBrowser)

fun createBrowserSession(dataDir: Path, log: (String) -> Unit): BrowserSession {
    val cfg = LoginConfig.production()
    val slots = ProfileSlots(dataDir, log)
    return BrowserSession(BrowserGoogleLogin(dataDir, log, cfg, slots), KeptEdge(slots, log, cfg))
}

/** Для удаления программы и `Lyra.exe --stop-browser`: завершить скрытый браузер профилей Lyra, ничего не удаляя. */
fun stopKeptBrowser(dataDir: Path) {
    val slots = ProfileSlots(dataDir) {}
    listOf("p1", "p2", "../login-profile").forEach { slots.killProcesses(slots.dir(it).normalize()) }
}
fun createSecretStore(dataDir: Path, log: (String) -> Unit): SecretStore = createSecretStoreImpl(dataDir, log)
fun createMediaControls(log: (String) -> Unit): MediaControls = createMediaControlsImpl(log)
/** [activateRunning] — если копия уже запущена, вывести её окно на передний план (при автозапуске в трей — нет). */
fun acquireSingleInstance(dataDir: Path, activateRunning: Boolean = true): SingleInstance = FileSocketSingleInstance(dataDir, activateRunning)

/** Просит работающую копию завершиться (для `Lyra.exe --quit` и установщика). true — запрос доставлен; копии может не быть. */
fun requestRunningInstanceExit(dataDir: Path): Boolean = FileSocketSingleInstance.sendCommand(dataDir, "EXIT")

/**
 * Красит родную полосу заголовка окна Windows под тему: тёмные или светлые кнопки и цвет фона [backgroundArgb] (0xAARRGGBB).
 * Окно должно быть уже создано (displayable), видимым быть не обязано. Не Windows, старая сборка или ошибка вызова: ничего не происходит.
 */
fun setTitleBarTheme(window: java.awt.Window, dark: Boolean, backgroundArgb: Int) {
    if (!isWindows()) return
    try {
        applyTitleBar(com.sun.jna.platform.win32.WinDef.HWND(com.sun.jna.Native.getWindowPointer(window)), dark, backgroundArgb)
    } catch (_: Throwable) {}
}

/**
 * Удаляет остатки прошлого входа (одноразовый профиль браузера с сессией), если процесс был убит посреди входа,
 * и завершает скрытый браузер, переживший приложение. Сохранённый профиль не удаляется.
 * Вызывать при старте приложения, до любого входа. Журнал без секретов.
 */
fun cleanupLoginLeftovers(dataDir: Path, log: (String) -> Unit) {
    val slots = ProfileSlots(dataDir, log)
    if (java.nio.file.Files.exists(slots.root)) {
        val active = slots.active()
        (if (active != null) listOf(active.slot) else listOf("p1", "p2")).forEach { slots.killProcesses(slots.dir(it)) }
        slots.removeUnused()
    }
    val dir = dataDir.resolve("login-profile")
    if (!java.nio.file.Files.exists(dir)) return
    // браузер с этим профилем мог пережить приложение: он наш, закрываем
    ProfileBrowser(dir).processes().forEach { it.destroyForcibly() }
    repeat(5) {
        runCatching { dir.toFile().deleteRecursively() }
        if (!java.nio.file.Files.exists(dir)) { log("удалён остаток профиля входа от прошлого запуска"); return }
        Thread.sleep(300)
    }
    log("остаток профиля входа удалить не удалось (занят процессом браузера?)")
}

internal fun isWindows(): Boolean = System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)
