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

fun createGoogleLogin(dataDir: Path, log: (String) -> Unit): GoogleLogin = BrowserGoogleLogin(dataDir, log, LoginConfig.production())
fun createSecretStore(dataDir: Path, log: (String) -> Unit): SecretStore = createSecretStoreImpl(dataDir, log)
fun createMediaControls(log: (String) -> Unit): MediaControls = createMediaControlsImpl(log)
fun acquireSingleInstance(dataDir: Path): SingleInstance = FileSocketSingleInstance(dataDir)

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
 * Удаляет остатки прошлого входа (одноразовый профиль браузера с сессией), если процесс был убит посреди входа.
 * Вызывать при старте приложения, до любого входа. Журнал без секретов.
 */
fun cleanupLoginLeftovers(dataDir: Path, log: (String) -> Unit) {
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
