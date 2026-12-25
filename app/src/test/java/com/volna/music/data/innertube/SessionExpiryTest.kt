package com.volna.music.data.innertube

import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.model.Account
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionExpiryTest {
    private class Auth : AuthRepository {
        override val state: StateFlow<AuthState> = MutableStateFlow(AuthState.LoggedIn(Account("T")))
        override val sessionKey: String? = "k1"
        val verified = mutableListOf<String?>()
        var legacyReports = 0
        override fun reportSessionExpired() { legacyReports++ }
        var refreshOnVerify = false
        override var browserRevision = 0L
        override suspend fun verifyAndReportExpired(sentKey: String?) { verified += sentKey; if (refreshOnVerify) browserRevision++ }
        override suspend fun completeLogin(cookies: String) = Unit
        override suspend fun logout() = Unit
        override suspend fun availableAccounts() = emptyList<Account>()
        override suspend fun selectAccount(account: Account) = Unit
        override suspend fun authHeaders(origin: String) = mapOf("Origin" to origin)
        override suspend fun visitorData() = "vd"
    }

    private fun client(auth: Auth, code: Int, body: String = "{}"): InnertubeClient {
        val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("m")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }).build()
        return InnertubeClient(http, Json { ignoreUnknownKeys = true }, auth, InnertubeConfig(retryBaseDelayMs = 1))
    }

    @Test fun webRemix403GoesThroughVerificationWithSentSessionKey() = runBlocking {
        val auth = Auth()
        runCatching { client(auth, 403).post("browse") }
        assertEquals(listOf<String?>("k1"), auth.verified)
        assertEquals(0, auth.legacyReports)
    }

    @Test fun androidMusic401IsNotSessionExpiry() = runBlocking {
        val auth = Auth()
        runCatching { client(auth, 401).post("player", kind = InnertubeClientKind.ANDROID_MUSIC) }
        assertTrue(auth.verified.isEmpty())
        assertEquals(0, auth.legacyReports)
    }

    private val guestAnswer = """{"responseContext":{"serviceTrackingParams":[{"service":"GFEEDBACK","params":[{"key":"logged_in","value":"0"}]}]}}"""

    @Test fun guestAnswerWithHttp200IsVerified() = runBlocking {
        val auth = Auth()
        client(auth, 200, guestAnswer).post("browse")
        assertEquals(listOf<String?>("k1"), auth.verified)
    }

    @Test(timeout = 60_000) fun requestIsRepeatedOnceWhenBrowserCookiesWereRefreshed() = runBlocking {
        val auth = Auth().apply { refreshOnVerify = true }
        runCatching { client(auth, 200, guestAnswer).post("browse") }
        assertEquals("один повтор, не цикл", 2, auth.verified.size)
    }

    /** Личный запрос не выдаёт «гостевой» ответ за пустую коллекцию, даже если выход не подтвердился. */
    @Test fun personalRequestFailsOnGuestAnswerAndLogsIt() = runBlocking {
        val auth = Auth()
        val log = mutableListOf<String>()
        val old = InnertubeLog.sink
        InnertubeLog.sink = { _, m, _ -> log += m }
        try {
            val r = runCatching { client(auth, 200, guestAnswer).post("browse", personal = "коллекция X") }
            assertTrue(r.exceptionOrNull() is InnertubeOperationException)
            runCatching { client(auth, 500, "секретное тело").post("like/like", personal = "оценка") }
        } finally {
            InnertubeLog.sink = old
        }
        assertTrue(log.any { it == "не удалось: коллекция X, InnertubeOperationException" })
        assertTrue(log.any { it == "не удалось: оценка, InnertubeHttpException HTTP 500" })
        assertTrue(log.none { "секретное" in it })
    }

    @Test fun blockPage403IsNotExpiry() = runBlocking {
        val auth = Auth()
        runCatching { client(auth, 403, "<html><body>Sorry</body></html>").post("browse") }
        assertTrue(auth.verified.isEmpty())
    }

    @Test fun serverErrorsAreNotExpiry() = runBlocking {
        val auth = Auth()
        runCatching { client(auth, 500).post("browse") }
        assertTrue(auth.verified.isEmpty())
    }
}
