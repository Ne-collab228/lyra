// TEMP: удалить при интеграции
package com.volna.music.data.innertube.di

import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.model.Account
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import javax.inject.Inject
import javax.inject.Singleton

/** Фейковый гостевой AuthRepository: visitorData получает сам через /visitor_id. */
@Singleton
class FakeGuestAuthRepository @Inject constructor(
    private val http: OkHttpClient,
    private val json: Json,
) : AuthRepository {
    override val state: StateFlow<AuthState> = MutableStateFlow(AuthState.Guest)

    private val mutex = Mutex()
    @Volatile private var visitor: String? = null

    override suspend fun completeLogin(cookies: String) = Unit
    override suspend fun logout() = Unit
    override suspend fun availableAccounts(): List<Account> = emptyList()
    override suspend fun selectAccount(account: Account) = Unit

    override suspend fun authHeaders(origin: String): Map<String, String> =
        mapOf("X-Goog-Visitor-Id" to visitorData(), "Origin" to origin)

    override suspend fun visitorData(): String {
        visitor?.let { return it }
        return mutex.withLock {
            visitor ?: fetch().also { visitor = it }
        }
    }

    private suspend fun fetch(): String = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("context", buildJsonObject {
                put("client", buildJsonObject {
                    put("clientName", "WEB_REMIX"); put("clientVersion", "1.20261207.01.00"); put("hl", "ru"); put("gl", "RU")
                })
            })
        }.toString()
        val req = Request.Builder().url("https://music.youtube.com/youtubei/v1/visitor_id?prettyPrint=false")
            .post(body.toRequestBody("application/json".toMediaType()))
            .header("Origin", "https://music.youtube.com")
            .build()
        http.newCall(req).execute().use { r ->
            val root = json.parseToJsonElement(r.body.string())
            root.jsonObject["responseContext"]?.jsonObject?.get("visitorData")?.jsonPrimitive?.content.orEmpty()
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class TempBindingsModule {
    @Binds @Singleton
    abstract fun auth(impl: FakeGuestAuthRepository): AuthRepository
}
