package com.volna.music.desktop.debug

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.volna.music.data.stats.ListenEntity
import com.volna.music.data.stats.StatsDao
import com.volna.music.desktop.di.AppContainer
import com.volna.music.domain.model.Account
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.ClipResolver
import com.volna.music.domain.ClipStream
import com.volna.music.domain.QueueSource
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.StreamAttempt
import com.volna.music.domain.StreamInfo
import com.volna.music.domain.StreamResolver
import com.volna.music.domain.SettingsRepository
import com.volna.music.domain.model.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Только для проверок и скриншотов: `-Dlyra.demo=1` подменяет сеть выдуманными данными (артисты, альбомы, плейлисты,
 * тексты, статистика), «вход» выдуманным локальным аккаунтом (`-Dlyra.demo=guest` — гость, `expired` — гость с истёкшим входом) и поток — синтезированным
 * звуком с локального адреса. Настоящие данные аккаунта не используются.
 *
 * `-Dlyra.demo.clip=<файл.mp4>` — подставной клип у любого трека (отдаётся тем же локальным сервером по Range),
 * `-Dlyra.demo.play=1` — сразу начать играть (для замеров).
 */
object DemoMode {
    val enabled: Boolean get() = System.getProperty("lyra.demo") != null
    private val expired: Boolean get() = System.getProperty("lyra.demo") == "expired"
    private val signedIn: Boolean get() = System.getProperty("lyra.demo") != "guest" && !expired
    private val offline: Boolean get() = System.getProperty("lyra.demo") == "offline"

    fun install(c: AppContainer) {
        if (!enabled) return
        val auth = DemoAuth(signedIn, expired)
        val repo = DemoMusic(offline) { auth.state.value is AuthState.Guest }
        val clip = System.getProperty("lyra.demo.clip")?.let(::File)?.takeIf { it.isFile }
        val server = DemoAudioServer(clip).also { it.start() }
        if (clip != null) c.registry.bind<ClipResolver> { DemoClips(server.port, clip) }
        c.registry.bind<MusicRepository> { repo }
        if (offline) c.registry.bind<com.volna.music.domain.NetworkMonitor> { object : com.volna.music.domain.NetworkMonitor {
            override val isOnline = MutableStateFlow(false)
            override val isWifi = MutableStateFlow(false)
        } }
        c.registry.bind<AuthRepository> { auth }
        c.registry.bind<StreamResolver> { DemoStreamResolver(server.port) }
        c.appScope.launch {
            val s = c.registry.get<SettingsRepository>()
            val theme = System.getProperty("lyra.theme")?.let { n -> runCatching { com.volna.music.domain.ThemeMode.valueOf(n) }.getOrNull() }
            if (System.getProperty("lyra.onboarding") == null) s.update { it.copy(onboardingDone = true) }
            if (System.getProperty("lyra.tour") == null) s.update { it.copy(tourDone = true) }
            if (System.getProperty("lyra.newYear") == null) s.update { it.copy(newYearAsked = true) }
            // демо-прогоны не спрашивают о жанрах и не ходят в Apple
            if (System.getProperty("lyra.genres") == null) s.update { it.copy(genreConsent = com.volna.music.domain.GenreConsent.NO) }
            if (theme != null) { kotlinx.coroutines.delay(2500); s.update { it.copy(theme = theme) } }
            seedStats(c.registry.get(), repo)
            if (System.getProperty("lyra.demo.play") != null) c.player.playQueue(repo.allTracks.take(8), 0, QueueSource.Other)
        }
    }

    private suspend fun seedStats(dao: StatsDao, repo: DemoMusic) {
        if (dao.allListens().isNotEmpty()) return
        val now = System.currentTimeMillis()
        val day = 86_400_000L
        val tracks = repo.allTracks
        val rnd = java.util.Random(7)
        val sources = listOf("WAVE", "ALBUM", "PLAYLIST", "SEARCH", "LIKED")
        for (i in 0 until 260) {
            val t = tracks[(rnd.nextInt(tracks.size) * (1 + rnd.nextInt(3))) % tracks.size]
            val started = now - (rnd.nextInt(45) * day) - rnd.nextInt(14) * 3_600_000L - 600_000L - i
            val dur = t.durationMs ?: 200_000L
            val played = if (rnd.nextInt(5) == 0) 20_000L else dur - rnd.nextInt(8_000)
            val artistsJson = "[" + t.artists.joinToString(",") { a -> "{\"id\":\"${a.id}\",\"name\":\"${a.name}\"}" } + "]"
            dao.upsertListen(
                ListenEntity(
                    id = "demo-$i", videoId = t.videoId, title = t.title, artistsJson = artistsJson,
                    albumId = t.album?.id, albumTitle = t.album?.title, durationMs = dur, thumbnailUrl = null,
                    startedAt = started, playedMs = played, source = sources[rnd.nextInt(sources.size)], offline = false,
                    outcome = if (played < 30_000) "SKIPPED" else "COMPLETED", counted = played >= 30_000,
                    tags = "", finished = true,
                ),
            )
        }
    }
}

private class DemoAuth(signedIn: Boolean, expired: Boolean) : AuthRepository {
    private val lost = MutableStateFlow(expired)
    override val sessionExpired: StateFlow<Boolean> get() = lost
    private val account = Account("Алексей Тестов", "demo@example.invalid", "@aleksey_demo")
    private val st = MutableStateFlow<AuthState>(if (signedIn) AuthState.LoggedIn(account) else AuthState.Guest)
    override val state: StateFlow<AuthState> get() = st
    override suspend fun completeLogin(cookies: String) { lost.value = false; st.value = AuthState.LoggedIn(account) }
    override suspend fun logout() { st.value = AuthState.Guest }
    override suspend fun availableAccounts(): List<Account> = listOf(account)
    override suspend fun selectAccount(account: Account) {}
    override suspend fun authHeaders(origin: String): Map<String, String> = emptyMap()
    override suspend fun visitorData(): String = "demo"
}

private class DemoStreamResolver(private val port: Int) : StreamResolver {
    override suspend fun resolve(videoId: String, quality: AudioQuality, forDownload: Boolean): StreamInfo {
        val len = DemoAudioServer.totalBytes()
        return StreamInfo(
            videoId, "http://127.0.0.1:$port/$videoId.wav", 0, "audio/wav", 352_000, len, DemoAudioServer.DURATION_MS,
            System.currentTimeMillis() + 3_600_000L, "demo", chunkSize = 1L shl 20,
        )
    }
    override fun invalidate(videoId: String) {}
    override suspend fun diagnose(videoId: String): List<StreamAttempt> = emptyList()
}

private class DemoClips(private val port: Int, private val file: File) : ClipResolver {
    override suspend fun clip(track: Track) = ClipStream(
        trackId = track.videoId, clipVideoId = "demo-clip", url = "http://127.0.0.1:$port/clip.mp4", itag = 136, mimeType = "video/mp4",
        width = 1280, height = 720, contentLength = file.length(), durationMs = null, expiresAtMs = System.currentTimeMillis() + 3_600_000L,
    )
    override fun invalidate(trackId: String) {}
}

/** Отдаёт синтезированный звук (бас, аккорд, верха) и подставной клип по HTTP с поддержкой Range. */
private class DemoAudioServer(private val clip: File?) {
    var port = 0
    fun start() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        port = server.address.port
        server.createContext("/") { ex -> serve(ex) }
        server.executor = java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r, "demo-audio").apply { isDaemon = true } }
        server.start()
    }

    private fun serve(ex: HttpExchange) {
        val id = ex.requestURI.path.trim('/').removeSuffix(".wav")
        val video = clip?.takeIf { ex.requestURI.path == "/clip.mp4" }
        val total = video?.length() ?: totalBytes()
        val range = ex.requestHeaders.getFirst("Range")?.removePrefix("bytes=")?.split("-")
        val from = range?.getOrNull(0)?.toLongOrNull() ?: 0L
        val to = (range?.getOrNull(1)?.toLongOrNull() ?: (total - 1)).coerceAtMost(total - 1)
        val data = if (video == null) bytes(id, from, to) else RandomAccessFile(video, "r").use { f ->
            ByteArray((to - from + 1).toInt()).also { f.seek(from); f.readFully(it) }
        }
        ex.responseHeaders.add("Content-Type", if (video == null) "audio/wav" else "video/mp4")
        ex.responseHeaders.add("Accept-Ranges", "bytes")
        if (range != null) {
            ex.responseHeaders.add("Content-Range", "bytes $from-$to/$total")
            ex.sendResponseHeaders(206, data.size.toLong())
        } else ex.sendResponseHeaders(200, data.size.toLong())
        try { ex.responseBody.use { it.write(data) } } catch (_: java.io.IOException) { /* плеер прервал запрос */ }
    }

    private fun bytes(id: String, from: Long, to: Long): ByteArray {
        val out = ByteArray((to - from + 1).toInt())
        val seed = (id.hashCode() and 0x7fffffff) % 12
        val root = 55.0 * Math.pow(2.0, seed / 12.0)
        for (i in out.indices) {
            val pos = from + i
            val b = if (pos < 44) header()[pos.toInt()] else {
                val sample = ((pos - 44) / 2).toInt()
                val lsb = (pos - 44) % 2 == 0L
                val v = sampleAt(sample, root)
                val s = (v * 32767).toInt().coerceIn(-32768, 32767)
                (if (lsb) s and 0xff else (s shr 8) and 0xff).toByte()
            }
            out[i] = b
        }
        return out
    }

    private fun sampleAt(n: Int, root: Double): Double {
        val t = n / RATE.toDouble()
        val beat = (t * 2.0) % 1.0
        val kick = sin(2 * PI * (50.0 + 90.0 * exp(-beat * 18)) * beat) * exp(-beat * 6) * 0.55
        val chord = (sin(2 * PI * root * 2 * t) + 0.6 * sin(2 * PI * root * 2.5 * t) + 0.5 * sin(2 * PI * root * 3 * t)) * 0.10
        val hat = if ((t * 8) % 1.0 < 0.05) (Math.random() - 0.5) * 0.2 else 0.0
        return kick + chord + hat
    }

    private fun header(): ByteArray {
        val dataLen = totalBytes() - 44
        return ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt((dataLen + 36).toInt()); put("WAVE".toByteArray()); put("fmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(RATE); putInt(RATE * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(dataLen.toInt())
        }.array()
    }

    companion object {
        const val RATE = 22_050
        const val DURATION_MS = 240_000L
        fun totalBytes(): Long = 44L + RATE * 2L * (DURATION_MS / 1000)
    }
}
