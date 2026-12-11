package com.volna.music.data.innertube

import java.util.Locale

/**
 * Настройки клиента InnerTube. Версию WEB_REMIX нужно периодически обновлять
 * (см. docs/research/youtube.md, §1.3): YouTube принимает и немного устаревшие версии,
 * но слишком старые получают урезанные ответы.
 */
data class InnertubeConfig(
    val clientName: String = CLIENT_NAME,
    val clientVersion: String = CLIENT_VERSION,
    val clientId: String = CLIENT_ID,
    /** Язык интерфейса ответов. По умолчанию русский. */
    val hl: String = "ru",
    /** Страна. По умолчанию — из локали устройства, иначе RU. */
    val gl: String = defaultCountry(),
    val baseUrl: String = BASE_URL,
    val userAgent: String = USER_AGENT,
    /** Сколько раз пытаться при сетевых ошибках и HTTP 5xx/429 (включая первую попытку). */
    val maxAttempts: Int = 3,
    val retryBaseDelayMs: Long = 400,
) {
    companion object {
        const val CLIENT_NAME = "WEB_REMIX"
        const val CLIENT_ID = "67"
        const val CLIENT_VERSION = "1.20261207.01.00"
        const val BASE_URL = "https://music.youtube.com/youtubei/v1/"
        const val ORIGIN = "https://music.youtube.com"
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"

        /** ANDROID_MUSIC нужен только для синхронизированного текста песен (не проверено на живом аккаунте). */
        const val ANDROID_MUSIC_NAME = "ANDROID_MUSIC"
        const val ANDROID_MUSIC_VERSION = "7.21.50"
        const val ANDROID_MUSIC_ID = "21"
        const val ANDROID_MUSIC_UA = "com.google.android.apps.youtube.music/7.21.50 (Linux; U; Android 14; ru_RU) gzip"

        fun defaultCountry(): String {
            val c = Locale.getDefault().country
            return if (c.length == 2) c.uppercase() else "RU"
        }
    }
}
