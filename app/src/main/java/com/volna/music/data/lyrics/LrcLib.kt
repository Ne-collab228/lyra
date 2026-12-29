package com.volna.music.data.lyrics

import com.volna.music.domain.model.LyricLine
import com.volna.music.domain.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Итог поиска таймингов. [Failed] — временный сбой (таймаут, 429, 5xx, нет сети): стоит спросить ещё раз. */
sealed interface LrcResult {
    data class Found(val lines: List<LyricLine>) : LrcResult
    data object NotFound : LrcResult
    data object Failed : LrcResult
}

/**
 * Запасной источник таймингов — https://lrclib.net. Уходит только название и исполнитель трека:
 * без cookie, авторизации и visitorData (отдельный клиент без CookieJar).
 */
@Singleton
class LrcLib @Inject constructor(http: OkHttpClient, private val json: Json) {
    private val client = http.newBuilder()
        .cookieJar(CookieJar.NO_COOKIES)
        .callTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

    /** Построчный текст для трека. [plain] — обычный текст YouTube, если есть (по нему сверяется письменность). */
    suspend fun find(track: Track, plain: String? = null): LrcResult = withContext(Dispatchers.Default) {
        val query = LyricsMatcher.query(track) ?: return@withContext LrcResult.NotFound
        try {
            var lines = LyricsMatcher.pick(query, search(query), plain)
            // База различает «ё» и «е»: если ничего не подошло, один повтор с «е».
            if (lines == null && (query.title + query.artists.first()).contains('ё', ignoreCase = true)) {
                val e = query.copy(title = query.title.withoutYo(), artists = query.artists.map { it.withoutYo() })
                lines = LyricsMatcher.pick(query, search(e), plain)
            }
            if (lines != null) LrcResult.Found(lines) else LrcResult.NotFound
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LrcResult.Failed
        }
    }

    suspend fun synced(track: Track): List<LyricLine>? = (find(track) as? LrcResult.Found)?.lines

    private fun String.withoutYo() = replace('ё', 'е').replace('Ё', 'Е')

    private suspend fun search(q: LyricsQuery): List<LyricsCandidate> {
        val url = "$BASE/api/search".toHttpUrl().newBuilder()
            .addQueryParameter("track_name", q.title)
            .addQueryParameter("artist_name", q.artists.first())
            .build()
        val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).header("Accept", "application/json").build()
        // Таймаут — это сбой, а не «не нашли».
        val body = withTimeoutOrNull(TIMEOUT_MS) { fetch(client.newCall(request)) } ?: throw IOException("LRCLIB: таймаут")
        return (json.parseToJsonElement(body) as? JsonArray).orEmpty().mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            fun str(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull
            LyricsCandidate(
                title = str("trackName") ?: return@mapNotNull null,
                artist = str("artistName") ?: return@mapNotNull null,
                album = str("albumName"),
                durationSec = str("duration")?.toDoubleOrNull(),
                syncedLrc = str("syncedLyrics"),
            )
        }
    }

    private suspend fun fetch(call: Call): String = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
            override fun onResponse(call: Call, response: Response) {
                try {
                    cont.resume(
                        response.use {
                            when {
                                it.isSuccessful -> it.body.string()
                                it.code == 400 || it.code == 404 -> "[]"
                                else -> throw IOException("LRCLIB: HTTP ${it.code}")
                            }
                        },
                    )
                } catch (e: IOException) {
                    cont.resumeWithException(e)
                }
            }
        })
    }

    companion object {
        const val SOURCE = "LRCLIB"
        private const val BASE = "https://lrclib.net"
        private const val USER_AGENT = "MusicPlayer/1.0"
        private const val TIMEOUT_MS = 5_000L
    }
}
