package com.volna.music.desktop.debug

import com.volna.music.desktop.platform.GoogleLogin
import com.volna.music.desktop.platform.LoginResult
import com.volna.music.desktop.platform.LoginStatus

/** Только для проверок: `-Dlyra.fakeLogin=slow` — «браузер», который 2 минуты блокирует поток и не реагирует на отмену. */
object DebugLogin {
    val override: GoogleLogin? get() = if (System.getProperty("lyra.fakeLogin") == "slow") object : GoogleLogin {
        override suspend fun login(onStatus: (LoginStatus) -> Unit): LoginResult {
            onStatus(LoginStatus.WaitingForUser)
            Thread.sleep(120_000)
            return LoginResult.Cancelled
        }
    } else null
}
