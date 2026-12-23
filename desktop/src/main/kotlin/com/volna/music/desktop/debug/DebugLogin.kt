package com.volna.music.desktop.debug

import com.volna.music.desktop.platform.GoogleLogin
import com.volna.music.desktop.platform.LoginResult
import com.volna.music.desktop.platform.LoginStatus

/**
 * Только для проверок: `-Dlyra.fakeLogin=slow` — «браузер», который 2 минуты блокирует поток и не реагирует на отмену;
 * `-Dlyra.fakeLogin=ok` — успешный вход с выдуманными cookie, только вместе с `-Dlyra.demo` (в сеть они не уходят).
 */
object DebugLogin {
    val override: GoogleLogin? get() = if (System.getProperty("lyra.fakeLogin") == "ok" && DemoMode.enabled) object : GoogleLogin {
        override suspend fun login(onStatus: (LoginStatus) -> Unit): LoginResult {
            onStatus(LoginStatus.WaitingForUser)
            kotlinx.coroutines.delay(1_500)
            onStatus(LoginStatus.ReadingSession)
            kotlinx.coroutines.delay(3_000)
            return LoginResult.Success("SAPISID=demo")
        }
    } else if (System.getProperty("lyra.fakeLogin") == "slow") object : GoogleLogin {
        override suspend fun login(onStatus: (LoginStatus) -> Unit): LoginResult {
            onStatus(LoginStatus.WaitingForUser)
            Thread.sleep(120_000)
            return LoginResult.Cancelled
        }
    } else null
}
