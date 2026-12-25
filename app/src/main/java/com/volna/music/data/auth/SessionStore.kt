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
    /** Когда выполнен вход (для журнала: сколько он прожил). */
    val loginAt: Long? = null,
    /** Когда вход признан недействительным; такой сеанс не используется, но пользователь о нём узнаёт и после перезапуска. */
    val expiredAt: Long? = null,
)

/** Зашифрованный файл сессии (cookie + visitorData + выбранный аккаунт). */
class SessionStore(private val file: File, private val box: SecretBox, private val json: Json) {
    /** Есть ли файл сессии (нужно, чтобы отличить «входа нет» от «не удалось прочитать сейчас»). */
    fun exists(): Boolean = file.exists()

    /**
     * Файл удаляется только если он заведомо непригоден: ключ потерян/не подходит (AEADBadTagException,
     * InvalidKeyException), блоб повреждён или JSON не разбирается. Любая другая ошибка (ввод-вывод, временный
     * сбой Keystore) — файл сохраняется, возвращается null, вызывающий может повторить позже.
     */
    @Synchronized
    fun load(): StoredSession? {
        if (!file.exists()) return null
        return try {
            json.decodeFromString(StoredSession.serializer(), String(box.decrypt(com.volna.music.util.readFileShared(file)), Charsets.UTF_8))
        } catch (e: Exception) {
            if (e.isPermanent()) file.delete()
            null
        }
    }

    private fun Throwable.isPermanent(): Boolean = generateSequence(this) { it.cause }.take(5).any {
        it is javax.crypto.BadPaddingException || it is java.security.InvalidKeyException ||
            it is IllegalArgumentException || it is kotlinx.serialization.SerializationException
    }

    @Synchronized
    fun save(s: StoredSession) {
        com.volna.music.util.writeFileAtomically(file, box.encrypt(json.encodeToString(StoredSession.serializer(), s).toByteArray(Charsets.UTF_8)))
    }

    @Synchronized
    fun clear() {
        file.delete()
    }
}
