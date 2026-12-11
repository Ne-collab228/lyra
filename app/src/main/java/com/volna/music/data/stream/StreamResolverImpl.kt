package com.volna.music.data.stream

import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.StreamAttempt
import com.volna.music.domain.StreamInfo
import com.volna.music.domain.StreamResolver
import com.volna.music.domain.StreamUnavailableException
import com.volna.music.domain.model.AudioQuality
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * Цепочка клиентов с фолбэками (см. [Clients.defaultVariants]) + NewPipeExtractor как последний источник.
 * Порядок меняется автоматически по статистике [ClientHealth]. Каждый URL проверяется реальным Range-запросом.
 */
class StreamResolverImpl(
    private val player: PlayerFetcher,
    private val ranges: RangeChecker,
    private val newPipe: NewPipeFetcher,
    private val auth: AuthRepository,
    private val health: ClientHealth,
    private val poTokens: PoTokenProvider = NoPoTokenProvider,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : StreamResolver {

    private val cache = ConcurrentHashMap<String, StreamInfo>()
    private val locks = ConcurrentHashMap<String, Mutex>()
    /** videoId → (ключ клиента → когда получил 403). Такие клиенты идут в конец цепочки для этого видео. */
    private val badForVideo = ConcurrentHashMap<String, ConcurrentHashMap<String, Long>>()

    private class Outcome(val attempt: StreamAttempt, val info: StreamInfo?)

    override suspend fun resolve(videoId: String, quality: AudioQuality, forDownload: Boolean): StreamInfo {
        val key = "$videoId|$quality|$forDownload"
        cache[key]?.let { if (it.expiresAtMs > clock()) return it else cache.remove(key) }
        val lock = locks.getOrPut(key) { Mutex() }
        lock.withLock {
            cache[key]?.let { if (it.expiresAtMs > clock()) return it else cache.remove(key) }
            val attempts = mutableListOf<StreamAttempt>()
            for (v in orderedVariants(videoId)) {
                val o = attemptVariant(v, videoId, quality, secondRange = forDownload)
                attempts += o.attempt
                if (o.info != null) {
                    cache[key] = o.info
                    return o.info
                }
            }
            val np = attemptNewPipe(videoId, quality, secondRange = forDownload)
            attempts += np.attempt
            if (np.info != null) {
                cache[key] = np.info
                return np.info
            }
            throw StreamUnavailableException(attempts)
        }
    }

    override fun invalidate(videoId: String) {
        val prefix = "$videoId|"
        for (k in cache.keys.filter { it.startsWith(prefix) }) {
            val info = cache.remove(k) ?: continue
            // кэшированный URL отдал 403 — клиент «виноват»
            health.recordLateFailure(info.client)
            badForVideo.getOrPut(videoId) { ConcurrentHashMap() }[info.client] = clock()
        }
    }

    override suspend fun diagnose(videoId: String): List<StreamAttempt> {
        val out = mutableListOf<StreamAttempt>()
        for (v in variantsFor()) out += attemptVariant(v, videoId, AudioQuality.HIGH, secondRange = true, forDiagnose = true).attempt
        out += attemptNewPipe(videoId, AudioQuality.HIGH, secondRange = true).attempt
        return out
    }

    private fun variantsFor(): List<ClientVariant> = Clients.defaultVariants(auth.state.value is AuthState.LoggedIn)

    private fun orderedVariants(videoId: String): List<ClientVariant> {
        val defaults = variantsFor()
        val byKey = defaults.associateBy { it.key }
        val ordered = ChainOrder.order(defaults.map { it.key }, health.snapshot(), clock()).map { byKey.getValue(it) }
        val bad = badForVideo[videoId]?.filterValues { clock() - it < BAD_TTL_MS }?.keys.orEmpty()
        return ordered.filter { it.key !in bad } + ordered.filter { it.key in bad }
    }

    private suspend fun attemptVariant(
        v: ClientVariant, videoId: String, quality: AudioQuality, secondRange: Boolean, forDiagnose: Boolean = false,
    ): Outcome {
        val t0 = clock()
        fun fail(error: String, itags: List<Int> = emptyList(), range: Boolean? = null, count: Boolean = true): Outcome {
            if (count) health.record(v.key, false)
            return Outcome(StreamAttempt(v.key, false, error, itags, range, clock() - t0), null)
        }
        val call = try {
            player.fetch(v, videoId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return fail(e.javaClass.simpleName + ": " + e.message)
        }
        val p = call.parsed ?: return fail(call.error ?: "нет ответа")
        if (!p.isOk) {
            // ERROR = «видео недоступно» — не вина клиента
            return fail("${p.status}: ${p.reason ?: ""}".trim().trimEnd(':'), count = p.status != "ERROR")
        }
        val usable = p.formats.filter { it.url != null && !N_PARAM.containsMatchIn(it.url) }
        val itags = usable.filter { it.isAudio }.map { it.itag }
        val fmt = QualityMapper.pick(usable, quality)
            ?: return fail(
                "нет прямых аудио-URL (SABR=${p.hasSabr}, HLS=${p.hasHls}, шифр/n=${p.cipherAudioCount + p.directAudio.size - itags.size})",
                itags,
            )
        return verify(v.key, v.spec.userAgent, fmt, p, v.spec.needsSecondRangeCheck || secondRange, v.spec.acceptsPoToken, videoId, t0, itags)
    }

    private suspend fun attemptNewPipe(videoId: String, quality: AudioQuality, secondRange: Boolean): Outcome {
        val t0 = clock()
        val r = try {
            newPipe.fetch(videoId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return Outcome(StreamAttempt(NEWPIPE, false, e.javaClass.simpleName + ": " + (e.message ?: "").lineSequence().first(), emptyList(), null, clock() - t0), null)
        }
        val itags = r.formats.map { it.itag }
        val fmt = QualityMapper.pick(r.formats, quality)
            ?: return Outcome(StreamAttempt(NEWPIPE, false, "нет прямых аудио-URL", itags, null, clock() - t0).also { health.record(NEWPIPE, false) }, null)
        val synth = ParsedPlayer("OK", null, r.formats, null, r.durationMs, null, null, null, false, false, null)
        return verify(NEWPIPE, r.userAgent, fmt, synth, secondRange, false, videoId, t0, itags)
    }

    private suspend fun verify(
        key: String, ua: String, fmt: PlayerFormat, p: ParsedPlayer, second: Boolean, pot: Boolean,
        videoId: String, t0: Long, itags: List<Int>,
    ): Outcome {
        var url = fmt.url!!
        if (pot) {
            val vd = runCatching { auth.visitorData() }.getOrNull()
            if (vd != null) runCatching { poTokens.gvsToken(videoId, vd) }.getOrNull()?.let { url += "&pot=" + it }
        }
        val headers = mapOf("User-Agent" to ua)
        val rc = ranges.check(url, headers, fmt.contentLength, second)
        if (!rc.ok) {
            health.record(key, false)
            return Outcome(StreamAttempt(key, false, rc.detail, itags, false, clock() - t0), null)
        }
        health.record(key, true)
        val info = StreamInfo(
            videoId = videoId,
            url = url,
            itag = fmt.itag,
            mimeType = fmt.mimeType,
            bitrate = fmt.effectiveBitrate,
            contentLength = fmt.contentLength,
            durationMs = p.durationMs ?: fmt.durationMs,
            expiresAtMs = expiryOf(url, p.expiresInSeconds),
            client = key,
            requestHeaders = headers,
            loudnessDb = p.loudnessDb ?: fmt.loudnessDb,
        )
        return Outcome(StreamAttempt(key, true, null, itags, if (second) true else null, clock() - t0), info)
    }

    /** min(expire из URL, now + expiresInSeconds) минус запас 5 минут. */
    internal fun expiryOf(url: String, expiresInSeconds: Long?): Long {
        val now = clock()
        val fromParam = EXPIRE_PARAM.find(url)?.groupValues?.get(1)?.toLongOrNull()?.times(1000)
        val fromTtl = expiresInSeconds?.let { now + it * 1000 }
        val raw = listOfNotNull(fromParam, fromTtl).minOrNull() ?: (now + DEFAULT_TTL_MS)
        return raw - SAFETY_MS
    }

    companion object {
        const val NEWPIPE = "NEWPIPE"
        private val N_PARAM = Regex("[?&]n=")
        private val EXPIRE_PARAM = Regex("[?&]expire=(\\d+)")
        private const val SAFETY_MS = 5 * 60_000L
        private const val DEFAULT_TTL_MS = 3 * 3600_000L
        private const val BAD_TTL_MS = 10 * 60_000L
    }
}
