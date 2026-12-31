package com.volna.music.data.stream

import com.volna.music.data.auth.CookieWaitLimit
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.StreamAttempt
import com.volna.music.domain.StreamInfo
import com.volna.music.domain.StreamResolver
import com.volna.music.domain.StreamUnavailableException
import com.volna.music.domain.model.AudioQuality
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/** Что умеет резолвер сверх контракта (для диагностики и плеера). */
interface StreamResolverExtras {
    /** Заранее резолвит трек (например, следующий в очереди), ошибки глотаются. */
    suspend fun prefetch(videoId: String, quality: AudioQuality)

    /** Альтернативный videoId, по которому реально играем вместо заблокированного [videoId]. */
    fun alternativeOf(videoId: String): String?
}

/** Постоянное хранилище соответствий «заблокированный videoId → альтернативный». */
interface AlternativeStore {
    fun load(): Map<String, String>
    fun save(map: Map<String, String>)

    /** Моменты записи (System.currentTimeMillis) для TTL; по умолчанию неизвестны (считаются свежими с момента загрузки). */
    fun loadTimes(): Map<String, Long> = emptyMap()
    fun saveTimes(times: Map<String, Long>) {}
}

/**
 * Цепочка: основная ступень (VISIONOS → IOS_PRODUCER → NewPipe) → [клиенты с cookie — только при LOGIN_REQUIRED или MAX у вошедшего]
 * → запасная ступень. Внутри ступени порядок задаёт статистика [ClientHealth]. Если не сыграл никто — ищем альтернативный
 * videoId того же трека ([AlternativeFinder]). Range-проверка пропускается для «доверенных» клиентов и делается фоном.
 */
class StreamResolverImpl(
    private val player: PlayerFetcher,
    private val ranges: RangeChecker,
    private val newPipe: NewPipeFetcher,
    private val auth: AuthRepository,
    private val health: ClientHealth,
    private val poTokens: PoTokenProvider = NoPoTokenProvider,
    private val js: JsPlayer = NoJsPlayer,
    private val alternatives: AlternativeFinder = NoAlternativeFinder,
    private val altStore: AlternativeStore? = null,
    private val scope: CoroutineScope? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val resolveTimeoutMs: Long = RESOLVE_TIMEOUT_MS,
    private val altTtlMs: Long = ALT_TTL_MS,
) : StreamResolver, StreamResolverExtras {

    private val cache = ConcurrentHashMap<String, StreamInfo>()
    private val locks = ConcurrentHashMap<String, Mutex>()
    /** videoId → (ключ клиента → когда получил 403). Такие клиенты идут в конец цепочки и всегда проверяются. */
    private val badForVideo = ConcurrentHashMap<String, ConcurrentHashMap<String, Long>>()
    private val altMap = ConcurrentHashMap<String, String>().also { m -> altStore?.let { m.putAll(runCatching { it.load() }.getOrDefault(emptyMap())) } }
    /** videoId → когда альтернатива найдена; без отметки (старые данные) считаем найденной «сейчас», чтобы TTL пошёл. */
    private val altTimes = ConcurrentHashMap<String, Long>().also { m ->
        val loaded = altStore?.let { runCatching { it.loadTimes() }.getOrDefault(emptyMap()) }.orEmpty()
        altMap.keys.forEach { k -> m[k] = loaded[k] ?: clock() }
    }

    private class Outcome(val attempt: StreamAttempt, val info: StreamInfo?, val loginRequired: Boolean = false)

    /** Звук этого трека прямо сейчас получает ссылку (поиск клипа ждёт, чтобы не мешать). */
    fun isResolving(videoId: String): Boolean = locks.any { (k, m) -> k.startsWith("$videoId|") && m.isLocked }

    override fun alternativeOf(videoId: String): String? = altMap[videoId]?.takeIf { altFresh(videoId) }

    private fun altFresh(videoId: String) = clock() - (altTimes[videoId] ?: 0L) < altTtlMs

    override suspend fun prefetch(videoId: String, quality: AudioQuality) {
        try {
            resolve(videoId, quality, false)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    override suspend fun resolve(videoId: String, quality: AudioQuality, forDownload: Boolean): StreamInfo {
        val key = "$videoId|$quality|$forDownload"
        cache[key]?.let { if (it.expiresAtMs > clock()) return it else cache.remove(key) }
        val lock = locks.getOrPut(key) { Mutex() }
        lock.withLock {
            cache[key]?.let { if (it.expiresAtMs > clock()) return it else cache.remove(key) }
            val info = try {
                // свежих cookie (Windows) ждём недолго: остальное время нужно клиентам без входа
                kotlinx.coroutines.withContext(CookieWaitLimit(COOKIE_WAIT_MS)) {
                    kotlinx.coroutines.withTimeout(resolveTimeoutMs) { resolveWithAlternatives(videoId, quality, forDownload) }
                }
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                // Это таймаут резолва, а не отмена вызывающего: отдаём обычную ошибку, а не CancellationException.
                throw StreamUnavailableException(listOf(StreamAttempt("resolve", false, "Таймаут резолва ${resolveTimeoutMs / 1000} с")))
            }
            cache[key] = info
            return info
        }
    }

    private suspend fun resolveWithAlternatives(videoId: String, quality: AudioQuality, forDownload: Boolean): StreamInfo {
        // уже знаем, что оригинал заблокирован, — сначала альтернатива
        // Запись старше TTL: сначала снова пробуем оригинал (его могли разблокировать).
        val knownAlt = altMap[videoId]?.takeIf { altFresh(videoId) }
        knownAlt?.let { alt ->
            runCatching { return chain(alt, quality, forDownload, mutableListOf()).copy(videoId = videoId) }
                .onFailure { if (it is CancellationException) throw it }
        }
        val attempts = mutableListOf<StreamAttempt>()
        try {
            return chain(videoId, quality, forDownload, attempts)
        } catch (e: StreamUnavailableException) {
            val alt = try {
                alternatives.find(videoId)
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                null
            }
            if (alt != null && alt != videoId) {
                val altAttempts = mutableListOf<StreamAttempt>()
                try {
                    val info = chain(alt, quality, forDownload, altAttempts).copy(videoId = videoId)
                    altMap[videoId] = alt
                    altTimes[videoId] = clock()
                    altStore?.let { runCatching { it.save(altMap.toMap()); it.saveTimes(altTimes.toMap()) } }
                    return info
                } catch (e2: StreamUnavailableException) {
                    throw StreamUnavailableException(e.attempts + e2.attempts.map { it.copy(client = "alt:${alt}:${it.client}") })
                }
            }
            throw e
        }
    }

    private suspend fun chain(videoId: String, quality: AudioQuality, forDownload: Boolean, attempts: MutableList<StreamAttempt>): StreamInfo {
        val loggedIn = auth.state.value is AuthState.LoggedIn
        var needAuth = false
        suspend fun run(keys: List<String>): StreamInfo? {
            for (k in orderedKeys(videoId, keys)) {
                val o = if (k == Clients.NEWPIPE) attemptNewPipe(videoId, quality, forDownload)
                else attemptVariant(Clients.variant(k) ?: continue, videoId, quality, forDownload)
                attempts += o.attempt
                if (o.info != null) return o.info
                if (o.loginRequired) needAuth = true
            }
            return null
        }
        val authFirst = loggedIn && quality == AudioQuality.MAX
        if (authFirst) run(Clients.AUTH)?.let { return it }
        run(Clients.MAIN)?.let { return it }
        if (loggedIn && !authFirst && needAuth) run(Clients.AUTH)?.let { return it }
        run(Clients.TAIL)?.let { return it }
        throw StreamUnavailableException(attempts)
    }

    /** Уже полученная ссылка на звук трека (самая лёгкая из действующих); нового запроса не делает. */
    fun cachedInfo(videoId: String): StreamInfo? {
        val prefix = "$videoId|"
        return cache.entries.filter { it.key.startsWith(prefix) && it.value.expiresAtMs > clock() }.minByOrNull { it.value.bitrate }?.value
    }

    override fun forget(videoId: String) {
        val prefix = "$videoId|"
        cache.keys.filter { it.startsWith(prefix) }.forEach { cache.remove(it) }
    }

    override fun knownBitrate(videoId: String): Int? {
        val prefix = "$videoId|"
        return cache.entries.firstOrNull { it.key.startsWith(prefix) }?.value?.bitrate?.takeIf { it > 0 }
    }

    override fun invalidate(videoId: String) {
        val prefix = "$videoId|"
        for (k in cache.keys.filter { it.startsWith(prefix) }) {
            val info = cache.remove(k) ?: continue
            // 403 на ещё не истёкшей ссылке — клиент «виноват»; обычное истечение клиента не штрафует
            if (info.expiresAtMs > clock()) {
                health.recordLateFailure(info.client)
                badForVideo.getOrPut(videoId) { ConcurrentHashMap() }[info.client] = clock()
            }
        }
    }

    override suspend fun diagnose(videoId: String): List<StreamAttempt> {
        val out = mutableListOf<StreamAttempt>()
        for (k in Clients.MAIN + Clients.TAIL + (if (auth.state.value is AuthState.LoggedIn) Clients.AUTH else emptyList())) {
            out += if (k == Clients.NEWPIPE) attemptNewPipe(videoId, AudioQuality.HIGH, true).attempt
            else attemptVariant(Clients.variant(k) ?: continue, videoId, AudioQuality.HIGH, secondRange = true, forceVerify = true).attempt
        }
        return out
    }

    private fun orderedKeys(videoId: String, keys: List<String>): List<String> {
        val ordered = ChainOrder.order(keys, health.snapshot(), clock())
        val bad = badForVideo[videoId]?.filterValues { clock() - it < BAD_TTL_MS }?.keys.orEmpty()
        return ordered.filter { it !in bad } + ordered.filter { it in bad }
    }

    private suspend fun attemptVariant(
        v: ClientVariant, videoId: String, quality: AudioQuality, secondRange: Boolean, forceVerify: Boolean = false,
    ): Outcome {
        val t0 = clock()
        fun fail(error: String, itags: List<Int> = emptyList(), range: Boolean? = null, count: Boolean = true, login: Boolean = false): Outcome {
            if (count) health.record(v.key, false)
            return Outcome(StreamAttempt(v.key, false, error, itags, range, clock() - t0), null, login)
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
            val login = p.status == "LOGIN_REQUIRED" || p.status == "AGE_VERIFICATION_REQUIRED"
            // ERROR / UNPLAYABLE (права, регион) — свойство видео, а не клиента; «перезагрузить страницу» — вина клиента
            val clientFault = p.status != "ERROR" &&
                (p.status != "UNPLAYABLE" || (p.reason ?: "").let { it.contains("reload", true) || it.contains("перезагруз", true) })
            return fail("${p.status}: ${p.reason ?: ""}".trim().trimEnd(':'), count = clientFault, login = login)
        }
        val itags = p.formats.filter { it.isAudio && it.isUsable }.map { it.itag }
        val fmt = QualityMapper.pick(p.formats, quality)
            ?: return fail("нет прямых аудио-URL (SABR=${p.hasSabr}, HLS=${p.hasHls}, itag=$itags)", itags)
        val url = js.materialize(videoId, fmt)
            ?: return fail("не удалось получить/расшифровать URL itag ${fmt.itag}", itags)
        return verify(v.key, v.spec.userAgent, fmt.copy(url = url), p, v.spec.needsSecondRangeCheck || secondRange, v.spec.acceptsPoToken, videoId, t0, itags, forceVerify)
    }

    private suspend fun attemptNewPipe(videoId: String, quality: AudioQuality, secondRange: Boolean): Outcome {
        val t0 = clock()
        val r = try {
            newPipe.fetch(videoId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val msg = e.javaClass.simpleName + ": " + (e.message ?: "").lineSequence().first()
            val login = msg.contains("sign in", true) || msg.contains("age", true) && msg.contains("restrict", true)
            health.record(Clients.NEWPIPE, false)
            return Outcome(StreamAttempt(Clients.NEWPIPE, false, msg, emptyList(), null, clock() - t0), null, login)
        }
        val itags = r.formats.map { it.itag }
        val fmt = QualityMapper.pick(r.formats, quality)
            ?: return Outcome(StreamAttempt(Clients.NEWPIPE, false, "нет прямых аудио-URL", itags, null, clock() - t0).also { health.record(Clients.NEWPIPE, false) }, null)
        val synth = ParsedPlayer("OK", null, r.formats, null, r.durationMs, null, null, null, false, false, null)
        return verify(Clients.NEWPIPE, r.userAgent, fmt, synth, secondRange, false, videoId, t0, itags, forceVerify = secondRange)
    }

    private suspend fun verify(
        key: String, ua: String, fmt: PlayerFormat, p: ParsedPlayer, second: Boolean, pot: Boolean,
        videoId: String, t0: Long, itags: List<Int>, forceVerify: Boolean,
    ): Outcome {
        var url = fmt.url!!
        if (pot) {
            val vd = runCatching { auth.visitorData() }.getOrNull()
            if (vd != null) runCatching { poTokens.gvsToken(videoId, vd) }.getOrNull()?.let { url += "&pot=" + it }
        }
        val headers = mapOf("User-Agent" to ua)
        val info = StreamInfo(
            videoId = videoId, url = url, itag = fmt.itag, mimeType = fmt.mimeType, bitrate = fmt.effectiveBitrate,
            contentLength = fmt.contentLength, durationMs = p.durationMs ?: fmt.durationMs,
            expiresAtMs = expiryOf(url, p.expiresInSeconds), client = key, requestHeaders = headers,
            loudnessDb = p.loudnessDb ?: fmt.loudnessDb,
        )
        val trusted = !forceVerify && !second && !badForVideo.containsKey(videoId) && health.snapshot()[key]?.trusted() == true
        if (trusted && scope != null) {
            // быстрый путь: отдаём сразу, проверяем фоном; провал → отзываем кэш и понижаем клиента
            scope.launch {
                val bg = ranges.check(url, headers, fmt.contentLength, false)
                if (!bg.ok) {
                    health.recordLateFailure(key)
                    badForVideo.getOrPut(videoId) { ConcurrentHashMap() }[key] = clock()
                    cache.keys.filter { it.startsWith("$videoId|") }.forEach { k -> if (cache[k]?.client == key) cache.remove(k) }
                } else health.record(key, true)
            }
            return Outcome(StreamAttempt(key, true, null, itags, null, clock() - t0), info)
        }
        val rc = ranges.check(url, headers, fmt.contentLength, second)
        if (!rc.ok) {
            health.record(key, false)
            return Outcome(StreamAttempt(key, false, rc.detail, itags, false, clock() - t0), null)
        }
        health.record(key, true)
        return Outcome(StreamAttempt(key, true, null, itags, if (second) true else null, clock() - t0), info)
    }

    internal fun expiryOf(url: String, expiresInSeconds: Long?): Long = expiryOf(url, expiresInSeconds, clock())

    companion object {
        const val NEWPIPE = Clients.NEWPIPE
        private val EXPIRE_PARAM = Regex("[?&]expire=(\\d+)")
        private const val SAFETY_MS = 5 * 60_000L
        private const val DEFAULT_TTL_MS = 3 * 3600_000L
        const val RESOLVE_TIMEOUT_MS = 20_000L
        const val COOKIE_WAIT_MS = 2_500L
        const val ALT_TTL_MS = 7L * 24 * 3600_000L
        private const val BAD_TTL_MS = 10 * 60_000L

        /** min(expire из URL, now + expiresInSeconds) минус запас 5 минут. */
        internal fun expiryOf(url: String, expiresInSeconds: Long?, now: Long): Long {
            val fromParam = EXPIRE_PARAM.find(url)?.groupValues?.get(1)?.toLongOrNull()?.times(1000)
            val fromTtl = expiresInSeconds?.let { now + it * 1000 }
            val raw = listOfNotNull(fromParam, fromTtl).minOrNull() ?: (now + DEFAULT_TTL_MS)
            return raw - SAFETY_MS
        }
    }
}
