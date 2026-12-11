package com.volna.music.data.auth

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class StoredAccount(
    val name: String,
    val email: String? = null,
    val handle: String? = null,
    val avatarUrl: String? = null,
    val pageId: String? = null,
)

/** Всё, что нужно для подписи запросов. Хранится зашифрованным. */
@Serializable
data class StoredSession(
    val cookies: String,
    val visitorData: String? = null,
    val dataSyncId: String? = null,
    /** Индекс аккаунта Google в браузерной сессии (X-Goog-AuthUser). */
    val authUser: Int = 0,
    val account: StoredAccount? = null,
)

/** Зашифрованный файл сессии (cookie + visitorData + выбранный аккаунт). */
class SessionStore(private val file: File, private val box: SecretBox, private val json: Json) {
    @Synchronized
    fun load(): StoredSession? {
        if (!file.exists()) return null
        return try {
            json.decodeFromString(StoredSession.serializer(), String(box.decrypt(file.readBytes()), Charsets.UTF_8))
        } catch (e: Exception) {
            // ключ потерян/файл повреждён — считаем, что входа нет
            file.delete()
            null
        }
    }

    @Synchronized
    fun save(s: StoredSession) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeBytes(box.encrypt(json.encodeToString(StoredSession.serializer(), s).toByteArray(Charsets.UTF_8)))
        if (!tmp.renameTo(file)) {
            file.delete()
            check(tmp.renameTo(file)) { "cannot write session" }
        }
    }

    @Synchronized
    fun clear() {
        file.delete()
    }
}
