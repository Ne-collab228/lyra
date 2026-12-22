// TEMP: удалить при слиянии с модулем :desktop-platform (временная копия контракта + простые заглушки).
package com.volna.music.desktop.platform

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.nio.file.Files
import java.nio.file.Path

sealed interface LoginStatus { data object OpeningBrowser : LoginStatus; data object WaitingForUser : LoginStatus; data object ReadingSession : LoginStatus }
sealed interface LoginResult {
    /** Cookie header for music.youtube.com in the form the Android AuthRepository stores. */
    class Success(val cookieHeader: String) : LoginResult
    data object Cancelled : LoginResult
    data class Failed(val reason: String, /** Russian, for the user */ val userMessage: String) : LoginResult
}
interface GoogleLogin { suspend fun login(onStatus: (LoginStatus) -> Unit): LoginResult }
/** Validates and normalises cookies pasted by hand; null if required ones are missing. */
fun parsePastedCookies(text: String): String? {
    val pairs = text.split(';').map { it.trim() }.filter { '=' in it }
    val names = pairs.map { it.substringBefore('=') }.toSet()
    return if ("SAPISID" in names || "__Secure-3PAPISID" in names) pairs.joinToString("; ") else null
}
/** Encrypted for the current Windows user (DPAPI). */
interface SecretStore { fun load(name: String): ByteArray?; fun save(name: String, value: ByteArray); fun delete(name: String) }
data class NowPlaying(val title: String, val artist: String, val album: String?, val coverUrl: String?, val isPlaying: Boolean, val positionMs: Long, val durationMs: Long?, val canNext: Boolean, val canPrevious: Boolean)
enum class MediaCommand { PLAY, PAUSE, TOGGLE, NEXT, PREVIOUS, STOP }
/** Windows media flyout, lock screen and hardware media keys. */
interface MediaControls : AutoCloseable { val commands: SharedFlow<MediaCommand>; fun update(now: NowPlaying?) }
/** Second start brings the first window to front. */
interface SingleInstance : AutoCloseable { val isPrimary: Boolean; fun onActivate(block: () -> Unit) }
fun createGoogleLogin(dataDir: Path, log: (String) -> Unit): GoogleLogin = object : GoogleLogin {
    override suspend fun login(onStatus: (LoginStatus) -> Unit): LoginResult = LoginResult.Failed("temp", "Вход пока недоступен в этой сборке.")
}
/** ЗАГЛУШКА: файлы без шифрования (только для разработки). */
fun createSecretStore(dataDir: Path, log: (String) -> Unit): SecretStore = object : SecretStore {
    private fun f(n: String) = dataDir.resolve("secrets").resolve("$n.bin")
    override fun load(name: String) = f(name).takeIf { Files.exists(it) }?.let { Files.readAllBytes(it) }
    override fun save(name: String, value: ByteArray) { Files.createDirectories(f(name).parent); Files.write(f(name), value) }
    override fun delete(name: String) { Files.deleteIfExists(f(name)) }
}
fun createMediaControls(log: (String) -> Unit): MediaControls = object : MediaControls {
    private val c = MutableSharedFlow<MediaCommand>()
    override val commands: SharedFlow<MediaCommand> = c.asSharedFlow()
    override fun update(now: NowPlaying?) {}
    override fun close() {}
}
fun acquireSingleInstance(dataDir: Path): SingleInstance = object : SingleInstance {
    override val isPrimary = true
    override fun onActivate(block: () -> Unit) {}
    override fun close() {}
}
