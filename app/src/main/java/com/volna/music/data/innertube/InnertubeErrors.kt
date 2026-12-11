package com.volna.music.data.innertube

import java.io.IOException

/** Базовое исключение слоя InnerTube. Сообщения — на русском, годятся для показа пользователю. */
open class InnertubeException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Нет сети / таймаут / обрыв соединения (после всех повторов). */
class InnertubeNetworkException(cause: IOException) :
    InnertubeException("Нет соединения с YouTube Music: ${cause.message ?: cause.javaClass.simpleName}", cause)

/** HTTP-ошибка. 401/403 с HTML «Sorry…» — обычно блокировка IP/капча. */
class InnertubeHttpException(val code: Int, val bodySnippet: String) :
    InnertubeException(
        when (code) {
            401 -> "YouTube Music отказал в доступе (HTTP 401): нужен вход в аккаунт"
            403 -> "YouTube Music отказал в доступе (HTTP 403): возможна блокировка IP или устаревшая сессия"
            404 -> "Страница не найдена на YouTube Music (HTTP 404)"
            429 -> "Слишком много запросов к YouTube Music (HTTP 429)"
            else -> "Ошибка YouTube Music (HTTP $code)"
        }
    )

/** Ответ получен, но разобрать его не удалось совсем (не JSON, пустой и т. п.). */
class InnertubeParseException(message: String, cause: Throwable? = null) :
    InnertubeException("Не удалось разобрать ответ YouTube Music: $message", cause)

/** Запрос принят, но сервер сообщил об ошибке операции (например, STATUS_FAILED при правке плейлиста). */
class InnertubeOperationException(message: String) : InnertubeException(message)
