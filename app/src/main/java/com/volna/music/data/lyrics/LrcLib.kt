package com.volna.music.data.lyrics

import com.volna.music.domain.model.LyricLine
import com.volna.music.domain.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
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

    /** Построчный текст для трека или null: не нашли, не совпало, сбой или таймаут. */
    suspend fun synced(track: Track): List<LyricLine>? {
        val query = LyricsMatcher.query(track) ?: return null
        return try {
            withTimeoutOrNull(TIMEOUT_MS) { LyricsMatcher.pick(query, search(query)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    private suspend fun search(q: LyricsQuery): List<LyricsCandidate> {
        val url = "$BASE/api/search".toHttpUrl().newBuilder()
            .addQueryParameter("track_name", q.title)
            .addQueryParameter("artist_name", q.artists.first())
            .build()
        val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).header("Accept", "application/json").build()
        val body = fetch(client.newCall(request)) ?: return emptyList()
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

    private suspend fun fetch(call: Call): String? = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
            override fun onResponse(call: Call, response: Response) {
                try {
                    cont.resume(response.use { if (it.isSuccessful) it.body.string() else null })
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
