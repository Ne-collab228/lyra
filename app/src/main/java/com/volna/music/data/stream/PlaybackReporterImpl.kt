package com.volna.music.data.stream

import com.volna.music.data.auth.WebRemix
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.PlaybackReporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * Отправка прослушиваний в историю YouTube (videostatsPlaybackUrl / videostatsWatchtimeUrl, ver=2).
 * Только при входе; все ошибки глушатся. Tracking-URL берётся из ответа /player клиента WEB_REMIX с cookie —
 * `c=` обязан совпадать с клиентом, получившим /player.
 */
class PlaybackReporterImpl(
    private val http: OkHttpClient,
    private val player: PlayerFetcher,
    private val auth: AuthRepository,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : PlaybackReporter {

    private class Session(val cpn: String, val playbackUrl: String?, val watchtimeUrl: String?, val startedAtMs: Long, val sessionKey: String?, var lastPosMs: Long = 0)

    internal val sessionCount: Int get() = sessions.size

    private val sessions = ConcurrentHashMap<String, Session>()

    override suspend fun reportStart(videoId: String) {
        // Новый трек / выход из аккаунта: сессии прежних треков больше не нужны (иначе карта растёт, если reportEnd не пришёл).
        if (auth.state.value !is AuthState.LoggedIn) { sessions.clear(); return }
        sessions.keys.removeAll { it != videoId }
        try {
            val p = player.fetch(ClientVariant(Clients.WEB_REMIX, true), videoId).parsed ?: return
            val s = Session(newCpn(), p.videostatsPlaybackUrl, p.videostatsWatchtimeUrl, clock(), auth.sessionKey)
            sessions.keys.removeAll { it != videoId }
            sessions[videoId] = s
            s.playbackUrl?.let { get(it, buildPlaybackQuery(s.cpn)) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    override suspend fun reportProgress(videoId: String, positionMs: Long) = watchtime(videoId, positionMs, final = false)

    override suspend fun reportEnd(videoId: String, positionMs: Long) {
        watchtime(videoId, positionMs, final = true)
        sessions.remove(videoId)
    }

    private suspend fun watchtime(videoId: String, positionMs: Long, final: Boolean) {
        if (auth.state.value !is AuthState.LoggedIn) { sessions.clear(); return }
        val s = sessions[videoId] ?: return
        // адреса отчётов выданы прежнему входу
        if (s.sessionKey != auth.sessionKey) { sessions.remove(videoId); return }
        val base = s.watchtimeUrl ?: return
        try {
            val q = buildWatchtimeQuery(s.cpn, s.lastPosMs, positionMs, (clock() - s.startedAtMs) / 1000.0, final)
            s.lastPosMs = positionMs
            get(base, q)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private suspend fun get(baseUrl: String, query: String) = withContext(Dispatchers.IO) {
        // Адрес берётся из ответа сервера, а запрос идёт с cookie аккаунта: чужой хост получить их не должен
        if (!isAllowedTrackingUrl(baseUrl)) return@withContext
        val origin = WebRemix.ORIGIN
        val rb = Request.Builder().url(appendQuery(baseUrl, query)).header("User-Agent", WebRemix.USER_AGENT).header("Referer", "$origin/")
        for ((k, v) in auth.authHeaders(origin)) rb.header(k, v)
        http.newCall(rb.build()).execute().close()
    }

    companion object {
        private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        private val rnd = SecureRandom()

        /** Client Playback Nonce: 16 символов [A-Za-z0-9_-]. */
        fun newCpn(): String = buildString { repeat(16) { append(ALPHABET[rnd.nextInt(ALPHABET.length)]) } }

        /** Только https и youtube.com с поддоменами (s.youtube.com, www.youtube.com и т.д.). */
        fun isAllowedTrackingUrl(url: String): Boolean {
            val u = url.toHttpUrlOrNull() ?: return false
            if (u.scheme != "https") return false
            val h = u.host.lowercase()
            return h == "youtube.com" || h.endsWith(".youtube.com")
        }

        fun buildPlaybackQuery(cpn: String) = "ver=2&c=WEB_REMIX&cpn=$cpn"

        fun buildWatchtimeQuery(cpn: String, startMs: Long, endMs: Long, realtimeSec: Double, final: Boolean): String {
            fun sec(ms: Long) = "%.3f".format(java.util.Locale.US, ms / 1000.0)
            return "ver=2&c=WEB_REMIX&cpn=$cpn&st=${sec(startMs)}&et=${sec(endMs)}&cmt=${sec(endMs)}" +
                "&rt=${"%.3f".format(java.util.Locale.US, realtimeSec)}&final=${if (final) 1 else 0}"
        }

        fun appendQuery(base: String, query: String): String = base + (if (base.contains('?')) "&" else "?") + query
    }
}
