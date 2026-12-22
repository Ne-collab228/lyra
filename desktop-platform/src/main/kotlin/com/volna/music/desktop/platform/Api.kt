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
interface SingleInstance : AutoCloseable { val isPrimary: Boolean; fun onActivate(block: () -> Unit) }

fun createGoogleLogin(dataDir: Path, log: (String) -> Unit): GoogleLogin = BrowserGoogleLogin(dataDir, log, LoginConfig.production())
fun createSecretStore(dataDir: Path, log: (String) -> Unit): SecretStore = createSecretStoreImpl(dataDir, log)
fun createMediaControls(log: (String) -> Unit): MediaControls = createMediaControlsImpl(log)
fun acquireSingleInstance(dataDir: Path): SingleInstance = FileSocketSingleInstance(dataDir)

internal fun isWindows(): Boolean = System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)
