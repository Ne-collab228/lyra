package com.volna.music.data.stream

import com.volna.music.data.innertube.InnertubeClient
import com.volna.music.data.innertube.InnertubeConfig
import com.volna.music.data.innertube.InnertubeHttpException
import com.volna.music.data.innertube.body
import com.volna.music.data.innertube.parse.PageParsers
import com.volna.music.data.innertube.parse.get
import com.volna.music.data.innertube.parse.str
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.ClipResolver
import com.volna.music.domain.ClipStream
import com.volna.music.domain.model.SearchFilter
import com.volna.music.domain.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/** Что нужно поиску клипа от YouTube Music. */
interface ClipCatalog {
    /** Ответ `next` по треку (с входом пользователя, если он есть: пара «песня ↔ клип» гостю не приходит). */
    suspend fun watch(videoId: String): JsonElement

    /** Ответ поиска с фильтром «Видео»; null — фильтра нет. */
    suspend fun searchVideos(query: String): JsonElement?
}

enum class ProbeResult {
    OK,

    /** Ссылка есть, но конец файла отдаёт 403: ограничение сессии. */
    TAIL_REFUSED,

    /** HTTP 429: YouTube просит остановиться. */
    THROTTLED,
    FAILED,
}

/** Проверка ссылки реальным Range-запросом. */
fun interface ClipProbe {
    suspend fun check(url: String, headers: Map<String, String>, contentLength: Long?): ProbeResult
}

/**
 * Один запрос конца файла. Без PO Token часть сессий YouTube отдаёт только первый мегабайт, а дальше — 403,
 * поэтому проверка начала ничего не доказывает, а если отдаётся конец, то отдаётся и начало.
 */
class RangeClipProbe(private val probe: RangeProbe) : ClipProbe {
    override suspend fun check(url: String, headers: Map<String, String>, contentLength: Long?): ProbeResult {
        val tail = contentLength?.let { (it - 1024).coerceAtLeast(0) } ?: UNKNOWN_TAIL
        val (code, bytes) = probe.fetchRange(url, headers, tail, 1024)
        return when {
            bytes > 0 -> ProbeResult.OK
            code == 429 -> ProbeResult.THROTTLED
            code == 403 -> ProbeResult.TAIL_REFUSED
            // размер неизвестен и файл короче — запрошенного места в нём просто нет
            code == 416 && contentLength == null -> ProbeResult.OK
            else -> ProbeResult.FAILED
        }
    }

    private companion object { const val UNKNOWN_TAIL = 1_100_000L }
}

/** Клип найден, но ссылку получить не вышло (сеть, 403, «вы не бот»): это не «клипа нет», результат не запоминается. */
class ClipUnavailableException(message: String) : IOException(message)

/**
 * Клип для трека: сам трек (если он видео) → официальная пара из `next` → поиск видео той же длины → тот же поиск
 * без совпадения длины (время приблизительное); затем ссылка на видеодорожку до 720p. Музыке не мешает: ждёт, пока
 * звук получит ссылку, не трогает статистику клиентов и кэш звука. Отступает при отказах YouTube (429, «вы не бот»):
 * блокировка сломала бы и музыку, поэтому цепочка сразу обрывается, а после [REFUSALS_TO_PAUSE] отказов подряд поиск
 * клипов молчит [PAUSE_MS]. Входа для клипа не нужно. Всё в памяти, на диск ничего не пишется.
 */
class ClipResolverImpl(
    private val catalog: ClipCatalog,
    private val player: PlayerFetcher,
    /** Те же клиенты с новым visitorData: только когда ссылка есть, а конец файла отдаёт 403 (раз на трек). */
    private val freshPlayer: PlayerFetcher?,
    private val newPipe: NewPipeFetcher,
    private val probe: ClipProbe,
    private val js: JsPlayer,
    private val loggedIn: () -> Boolean,
    /** Возвращается, когда звук этого трека уже получил ссылку (или не будет её получать). */
    private val awaitAudio: suspend (videoId: String) -> Unit = {},
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val timeoutMs: Long = TIMEOUT_MS,
) : ClipResolver {

    private class Entry(
        /** null — клипа нет. */
        val source: ClipCandidate?,
        val stream: ClipStream?,
        val client: String?,
        val savedAtMs: Long,
        val loggedIn: Boolean,
    )

    private sealed interface Attempt {
        class Ok(val stream: ClipStream, val client: String) : Attempt

        /** У этого видео нет подходящей картинки (или она статичная). */
        data object NoVideo : Attempt

        class Failed(val reason: String, val tailRefused: Boolean = false) : Attempt

        /** 429 или «вы не бот»: дальше не спрашиваем. */
        class Refused(val reason: String) : Attempt
    }

    /** Сколько обращений к плееру осталось на этот поиск: все кандидаты и клиенты вместе. */
    private class Budget(var left: Int = MAX_PLAYER_CALLS)

    private val cache = object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > CACHE_SIZE
    }
    private val locks = ConcurrentHashMap<String, Mutex>()

    /** trackId → (клиент → когда его ссылка отказала): такие идут в конец. */
    private val bad = ConcurrentHashMap<String, ConcurrentHashMap<String, Long>>()

    /** Треки, для которых повтор с новым visitorData уже был. */
    private val freshUsed: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Отказов YouTube подряд; сбрасывается удачным ответом. */
    private var refusals = 0
    private var pausedUntilMs = 0L

    @Synchronized
    private fun checkPause() {
        if (clock() < pausedUntilMs) throw ClipUnavailableException("Клип: пауза после отказов YouTube")
    }

    @Synchronized
    private fun refused(reason: String): Nothing {
        // счётчик не обнуляется по окончании паузы: ещё один отказ — и снова тишина
        if (++refusals >= REFUSALS_TO_PAUSE) pausedUntilMs = clock() + PAUSE_MS
        throw ClipUnavailableException("Клип: YouTube отказал ($reason)")
    }

    @Synchronized
    private fun answered() {
        refusals = 0
    }

    private suspend fun <T> catalogCall(block: suspend () -> T): T = try {
        block()
    } catch (e: InnertubeHttpException) {
        if (e.code == 429) refused("HTTP 429")
        throw e
    }

    private fun entry(id: String): Entry? = synchronized(cache) { cache[id] }

    private fun store(id: String, e: Entry) {
        synchronized(cache) { cache[id] = e }
    }

    /** Готовый ответ из кэша; второе значение false — придётся искать. */
    private fun cached(id: String): Pair<ClipStream?, Boolean> {
        val e = entry(id) ?: return null to false
        if (e.stream != null) return if (e.stream.expiresAtMs > clock()) e.stream to true else null to false
        // «клипа нет» помним, пока не изменился вход (вошедшему могут прислать пару) и не вышел срок
        val none = e.source == null && e.loggedIn == loggedIn() && clock() - e.savedAtMs < NO_CLIP_TTL_MS
        return null to none
    }

    override suspend fun clip(track: Track): ClipStream? {
        val id = track.videoId
        cached(id).let { (stream, hit) -> if (hit) return stream }
        checkPause()
        awaitAudio(id)
        return locks.getOrPut(id) { Mutex() }.withLock {
            cached(id).let { (stream, hit) -> if (hit) return@withLock stream }
            checkPause()
            try {
                withTimeout(timeoutMs) { find(track) }
            } catch (e: TimeoutCancellationException) {
                throw ClipUnavailableException("Клип: таймаут ${timeoutMs / 1000} с")
            }
        }
    }

    override fun invalidate(trackId: String) {
        synchronized(cache) {
            val e = cache[trackId] ?: return
            val stream = e.stream
            if (stream == null) {
                if (e.source == null) cache.remove(trackId)
                return
            }
            // 403 на ещё не истёкшей ссылке — в следующий раз сначала другой клиент
            if (stream.expiresAtMs > clock() && e.client != null) {
                bad.getOrPut(trackId) { ConcurrentHashMap() }[e.client.removeSuffix(FRESH)] = clock()
            }
            cache[trackId] = Entry(e.source, null, null, e.savedAtMs, e.loggedIn)
        }
    }

    private suspend fun find(track: Track): ClipStream? {
        val id = track.videoId
        val logged = loggedIn()
        val budget = Budget()
        // клип уже был найден (ссылка истекла или отказала) — повторно не ищем
        val known = entry(id)?.source
        if (known != null) {
            resolve(budget, track, known)?.let { return remember(id, known, it, logged) }
        } else if (track.isVideo) {
            // пользовательское видео: другой клип к нему только разъедется по времени
            val self = ClipCandidate(id)
            resolve(budget, track, self)?.let { return remember(id, self, it, logged) }
        } else {
            val info = ClipPairs.parse(catalogCall { catalog.watch(id) }, id)
            // в выдаче и на полках длительность бывает не указана — берём из ответа next
            val timed = if (track.durationMs != null) track else track.copy(durationMs = info.selfDurationMs)
            val direct = listOfNotNull(ClipCandidate(id).takeIf { info.selfType in ClipTypes.SELF_VIDEO }, info.pair?.takeIf { !it.loose })
            for (c in direct) resolve(budget, timed, c)?.let { return remember(id, c, it, logged) }
            val hits = if (info.selfType == PODCAST) emptyList() else search(timed)
            ClipSearch.pick(timed, hits)?.let { h ->
                val c = ClipCandidate(h.videoId)
                resolve(budget, timed, c, sameLength = true)?.let { return remember(id, c, it, logged) }
            }
            // точного нет: тот же клип другой длины — сначала официальная пара, потом найденные
            val approximate = listOfNotNull(info.pair?.takeIf { it.loose }) +
                ClipSearch.pickLoose(timed, hits).take(LOOSE_TRIES).map { ClipCandidate(it.videoId, loose = true) }
            for (c in approximate.distinctBy { it.videoId }) resolve(budget, timed, c)?.let { return remember(id, c, it, logged) }
        }
        store(id, Entry(null, null, null, clock(), logged))
        return null
    }

    private fun remember(id: String, source: ClipCandidate, ok: Attempt.Ok, logged: Boolean): ClipStream {
        store(id, Entry(source, ok.stream, ok.client, clock(), logged))
        return ok.stream
    }

    private suspend fun search(track: Track): List<VideoHit> {
        if (track.artists.isEmpty()) return emptyList()
        val response = catalogCall { catalog.searchVideos((track.artistsText + " " + track.title).trim()) } ?: return emptyList()
        return ClipSearch.parse(response)
    }

    /** null — у этого видео картинки для фона нет. Бросает [ClipUnavailableException], если ссылку получить не вышло. */
    private suspend fun resolve(budget: Budget, track: Track, source: ClipCandidate, sameLength: Boolean = false): Attempt.Ok? {
        val badNow = bad[track.videoId]?.filterValues { clock() - it < BAD_TTL_MS }?.keys.orEmpty()
        val keys = ArrayDeque(listOf(Clients.VISIONOS.key, Clients.IOS_PRODUCER.key, Clients.NEWPIPE).sortedBy { it in badNow })
        val failures = ArrayList<String>()
        while (keys.isNotEmpty()) {
            checkPause()
            // клиенты отдают одни SABR или пустые ответы: это не отказ, но перебирать всех кандидатов незачем
            if (budget.left-- <= 0) throw ClipUnavailableException("Клип: ссылка не получена (обращений к плееру: $MAX_PLAYER_CALLS)")
            val key = keys.removeFirst()
            when (val a = attempt(key, track.videoId, source)) {
                is Attempt.Refused -> refused("$key: ${a.reason}")
                is Attempt.Ok -> {
                    answered()
                    val expected = track.durationMs
                    val actual = a.stream.durationMs
                    if (sameLength && expected != null && actual != null && abs(expected - actual) > ClipTypes.DURATION_TOLERANCE_MS) return null
                    // неточный клип оказался тизером или часовой записью
                    if (source.loose && actual != null && !ClipTypes.plausibleLength(actual, expected)) return null
                    return a
                }
                Attempt.NoVideo -> {
                    answered()
                    return null
                }
                is Attempt.Failed -> {
                    if (a.reason.isNotEmpty()) failures += "$key: ${a.reason}"
                    val plain = key != Clients.NEWPIPE && !key.endsWith(FRESH)
                    if (a.tailRefused && plain && freshPlayer != null && freshUsed.add(track.videoId)) keys.addFirst(key + FRESH)
                }
            }
        }
        if (failures.isNotEmpty()) throw ClipUnavailableException("Клип: ссылка не получена (${failures.joinToString("; ")})")
        return null
    }

    /** Failed с пустой причиной — этот клиент видео не отдаёт и не отдаст (удалено, права, регион): не ошибка сети. */
    private suspend fun attempt(key: String, trackId: String, source: ClipCandidate): Attempt {
        val videoId = source.videoId
        return try {
            if (key == Clients.NEWPIPE) {
                val r = newPipe.fetch(videoId)
                accept(key, trackId, source, r.videoFormats, r.durationMs, null, r.userAgent)
            } else {
                val variant = Clients.variant(key.removeSuffix(FRESH))!!
                val call = (if (key.endsWith(FRESH)) freshPlayer!! else player).fetch(variant, videoId)
                if (call.http == 429) return Attempt.Refused("HTTP 429")
                val p = call.parsed ?: return Attempt.Failed(call.error ?: "нет ответа")
                when {
                    p.isOk -> accept(key, trackId, source, p.formats, p.durationMs, p.expiresInSeconds, variant.spec.userAgent)
                    // возрастное ограничение и закрытое видео: клипа просто нет; остальное «войдите» — это «вы не бот»
                    p.status == "AGE_VERIFICATION_REQUIRED" -> Attempt.NoVideo
                    p.status == "LOGIN_REQUIRED" -> if (p.ageGate || NOT_FOR_GUEST.containsMatchIn(p.reason.orEmpty()) &&
                        !BOT.containsMatchIn(p.reason.orEmpty())
                    ) Attempt.NoVideo else Attempt.Refused("вы не бот")
                    else -> Attempt.Failed("")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val what = e.javaClass.simpleName
            val text = what + " " + e.message.orEmpty()
            when {
                "ReCaptcha" in what || "NotBot" in what || BOT.containsMatchIn(text) -> Attempt.Refused(what)
                "AgeRestricted" in what -> Attempt.NoVideo
                else -> Attempt.Failed(what)
            }
        }
    }

    private suspend fun accept(
        key: String, trackId: String, source: ClipCandidate, formats: List<PlayerFormat>,
        durationMs: Long?, expiresInSeconds: Long?, userAgent: String,
    ): Attempt {
        // ни одной видеодорожки у этого клиента (только SABR) — пробуем следующий
        if (formats.none { it.mimeType.startsWith("video/") && it.isUsable && !it.muxed }) return Attempt.Failed("")
        val f = ClipFormats.pick(formats) ?: return Attempt.NoVideo
        // неточному клипу нужна точная длина дорожки (по ней он идёт по кругу), а не округлённая до секунды
        val duration = if (source.loose) f.durationMs ?: durationMs else durationMs ?: f.durationMs
        if (ClipFormats.isStatic(f, duration)) return Attempt.NoVideo
        val url = js.materialize(source.videoId, f) ?: return Attempt.Failed("не удалось расшифровать URL")
        val headers = mapOf("User-Agent" to userAgent)
        when (probe.check(url, headers, f.contentLength)) {
            ProbeResult.OK -> Unit
            ProbeResult.TAIL_REFUSED -> return Attempt.Failed("конец файла: 403", tailRefused = true)
            ProbeResult.THROTTLED -> return Attempt.Refused("HTTP 429")
            ProbeResult.FAILED -> return Attempt.Failed("Range: отказ")
        }
        val stream = ClipStream(
            trackId = trackId, clipVideoId = source.videoId, url = url, itag = f.itag, mimeType = f.mimeType,
            width = f.width, height = f.height, contentLength = f.contentLength, durationMs = duration,
            expiresAtMs = StreamResolverImpl.expiryOf(url, expiresInSeconds, clock()), requestHeaders = headers,
            segments = source.segments, loose = source.loose,
        )
        return Attempt.Ok(stream, key)
    }

    companion object {
        private const val FRESH = "~"
        private const val PODCAST = "MUSIC_VIDEO_TYPE_PODCAST_EPISODE"
        private const val CACHE_SIZE = 200
        /** Сколько неточных кандидатов из поиска пробуем (первый может оказаться статичной картинкой). */
        private const val LOOSE_TRIES = 3
        const val MAX_PLAYER_CALLS = 6
        private const val NO_CLIP_TTL_MS = 6 * 3600_000L
        private const val BAD_TTL_MS = 10 * 60_000L
        const val REFUSALS_TO_PAUSE = 2
        const val PAUSE_MS = 30 * 60_000L
        private val BOT = Regex("""not a bot|\bbot\b|\bбот\b|не бот|\b429\b|too many requests""", RegexOption.IGNORE_CASE)
        private val NOT_FOR_GUEST = Regex("""\bage\b|возраст|inappropriate|private|ограниченн""", RegexOption.IGNORE_CASE)
        const val TIMEOUT_MS = 25_000L
        private const val AUDIO_SETTLE_MS = 1_000L
        private const val AUDIO_WAIT_MS = StreamResolverImpl.RESOLVE_TIMEOUT_MS

        /** Поиск клипа начинается после того, как звук получил ссылку. */
        suspend fun awaitAudio(streams: StreamResolverImpl, videoId: String) {
            if (streams.knownBitrate(videoId) != null) return
            // плеер мог ещё не начать резолв
            delay(AUDIO_SETTLE_MS)
            var waited = 0L
            while (streams.isResolving(videoId) && waited < AUDIO_WAIT_MS) {
                delay(200)
                waited += 200
            }
        }
    }
}

/**
 * Гостевой взгляд на вход: поиск клипов не попадает в историю поиска аккаунта, а новый visitorData для
 * повторной попытки не подменяет тот, с которым играет музыка.
 */
private class GuestAuth(
    private val real: AuthRepository,
    private val http: OkHttpClient,
    private val json: Json,
    private val fresh: Boolean,
) : AuthRepository by real {
    private val guest = MutableStateFlow<AuthState>(AuthState.Guest)
    private var visitor: String? = null
    override val state: StateFlow<AuthState> get() = guest
    override val sessionKey: String? get() = null
    override suspend fun awaitFreshCookies() {}
    override suspend fun authHeaders(origin: String): Map<String, String> = emptyMap()
    override suspend fun updateCookies(setCookieHeaders: List<String>, sentKey: String?) {}
    override suspend fun verifyAndReportExpired(sentKey: String?) {}

    /** Для поиска visitorData не нужен (пустая строка), для плеера — новый, свой на этот экземпляр. */
    override suspend fun visitorData(): String = if (!fresh) "" else visitor ?: withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("context", buildJsonObject {
                put("client", buildJsonObject {
                    put("clientName", InnertubeConfig.CLIENT_NAME)
                    put("clientVersion", InnertubeConfig.CLIENT_VERSION)
                    put("hl", "ru")
                })
            })
        }
        val request = Request.Builder().url(InnertubeConfig.BASE_URL + "visitor_id?prettyPrint=false")
            .header("User-Agent", InnertubeConfig.USER_AGENT)
            .header("Origin", InnertubeConfig.ORIGIN)
            .post(json.encodeToString(JsonObject.serializer(), body).toRequestBody("application/json".toMediaType()))
            .build()
        val raw = http.newCall(request).execute().use { r ->
            if (!r.isSuccessful) throw IOException("visitor_id: HTTP ${r.code}")
            json.parseToJsonElement(r.body.string())["responseContext"]["visitorData"].str ?: throw IOException("нет visitorData")
        }
        URLDecoder.decode(raw, "UTF-8").also { visitor = it }
    }
}

/** `next` — с входом пользователя, поиск — гостевой. */
class InnertubeClipCatalog(private val client: InnertubeClient, private val guest: InnertubeClient) : ClipCatalog {
    @Volatile private var videosParams: String? = null

    override suspend fun watch(videoId: String): JsonElement = client.post("next", body {
        put("videoId", videoId)
        put("playlistId", "RDAMVM$videoId")
        put("isAudioOnly", true)
        put("enablePersistentPlaylistPanel", true)
        put("tunerSettingValue", "AUTOMIX_SETTING_NORMAL")
        put("watchEndpointMusicSupportedConfigs", buildJsonObject {
            put("watchEndpointMusicConfig", buildJsonObject {
                put("hasPersistentPlaylistPanel", true)
                put("musicVideoType", ClipTypes.ATV)
            })
        })
    })

    override suspend fun searchVideos(query: String): JsonElement? {
        // params фильтра берутся из чипов выдачи (не зашиты) и запоминаются
        val params = videosParams
            ?: PageParsers.parseSearchChips(guest.post("search", body { put("query", query) }))[SearchFilter.VIDEOS]
            ?: return null
        videosParams = params
        return guest.post("search", body { put("query", query); put("params", params) })
    }
}

/** Сборка настоящего резолвера (Hilt и Windows). [http] — клиент с общим таймаутом вызова. */
fun createClipResolver(
    http: OkHttpClient,
    json: Json,
    auth: AuthRepository,
    config: InnertubeConfig,
    player: PlayerApi,
    js: JsPlayer,
    /** null — ждать звук не нужно (живые проверки). */
    streams: StreamResolverImpl?,
): ClipResolver = ClipResolverImpl(
    // свои клиенты без повторов: на 429 запрос не повторяется
    catalog = config.copy(maxAttempts = 1).let { once ->
        InnertubeClipCatalog(
            InnertubeClient(http, json, auth, once),
            InnertubeClient(http, json, GuestAuth(auth, http, json, fresh = false), once),
        )
    },
    player = player,
    freshPlayer = { variant, videoId ->
        PlayerApi(http, json, GuestAuth(auth, http, json, fresh = true), NoPoTokenProvider, js).fetch(variant, videoId)
    },
    newPipe = NewPipeSource(http),
    probe = RangeClipProbe(RangeProbe(http)),
    js = js,
    loggedIn = { auth.state.value is AuthState.LoggedIn },
    awaitAudio = { id -> streams?.let { ClipResolverImpl.awaitAudio(it, id) } },
)
