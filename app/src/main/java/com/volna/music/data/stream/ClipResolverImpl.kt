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
import com.volna.music.domain.ClipCheck
import com.volna.music.domain.ClipResolver
import com.volna.music.domain.ClipStream
import com.volna.music.domain.ReplacedClips
import com.volna.music.domain.model.SearchFilter
import com.volna.music.domain.model.Track
import com.volna.music.player.source.HttpStatusException
import com.volna.music.player.source.RangeSource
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
 *
 * Неточному клипу [align] ищет место песни по звуку: самая лёгкая звуковая дорожка клипа из того же ответа плеера и
 * звук песни по уже полученной ссылке. Клип с другой пометкой версии в названии показывается только после уверенного
 * совпадения звука; если звук обычного клипа не совпал, он остаётся фоном без синхронизации.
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
    /** null — по звуку не сравниваем. */
    private val aligner: ClipAligner? = null,
    /** Уже полученная ссылка на звук песни (та, по которой она играет); null — придётся спросить плеер. */
    private val songAudio: (videoId: String) -> RangeSource? = { null },
    /** Лимитная сеть (телефон): сверка качает лишние мегабайты, её пропускаем. */
    private val metered: () -> Boolean = { false },
) : ClipResolver {

    private class Entry(
        /** null — клипа нет. */
        val source: ClipCandidate?,
        val stream: ClipStream?,
        val client: String?,
        val savedAtMs: Long,
        val loggedIn: Boolean,
        /** Звуковая дорожка найденного клипа, для сравнения с песней. */
        val sound: Sound? = null,
        /** Клип с другой пометкой версии: заменит найденный, если звук того не совпадёт, а его — совпадёт. */
        val other: ClipCandidate? = null,
    )

    private class Sound(val videoId: String, val format: PlayerFormat, val userAgent: String)

    private sealed interface Attempt {
        class Ok(val stream: ClipStream, val client: String, val sound: Sound?) : Attempt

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

    /** Итог сравнения; [alignment] null — звук другой. */
    private class Compared(val alignment: ClipAlignment?)

    /** «трек|клип» → итог сравнения звука. Живёт до конца работы. */
    private val compared = object : LinkedHashMap<String, Compared>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Compared>?) = size > CACHE_SIZE
    }
    private val alignFailures = ConcurrentHashMap<String, Int>()
    private val alignLock = Mutex()

    /** trackId → (клиент → когда его ссылка отказала): такие идут в конец. */
    private val bad = ConcurrentHashMap<String, ConcurrentHashMap<String, Long>>()

    /** Треки, для которых повтор с новым visitorData уже был. */
    private val freshUsed: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Отказов YouTube подряд; сбрасывается удачным ответом. */
    private var refusals = 0
    private var pausedUntilMs = 0L

    @Synchronized
    private fun paused() = clock() < pausedUntilMs

    private fun checkPause() {
        if (paused()) throw ClipUnavailableException("Клип: пауза после отказов YouTube")
    }

    private fun refused(reason: String): Nothing {
        noteRefusal()
        throw ClipUnavailableException("Клип: YouTube отказал ($reason)")
    }

    @Synchronized
    private fun noteRefusal() {
        // счётчик не обнуляется по окончании паузы: ещё один отказ — и снова тишина
        if (++refusals >= REFUSALS_TO_PAUSE) pausedUntilMs = clock() + PAUSE_MS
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
        if (e.stream != null) return if (e.stream.expiresAtMs > clock()) prepared(id, e) to true else null to false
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
            cache[trackId] = Entry(e.source, null, null, e.savedAtMs, e.loggedIn, other = e.other)
        }
    }

    // ───── сверка по звуку ─────

    private fun alignKey(trackId: String, clipVideoId: String) = "$trackId|$clipVideoId"

    private fun memo(trackId: String, clipVideoId: String): Compared? =
        synchronized(compared) { compared[alignKey(trackId, clipVideoId)] }

    /** Карта времени, которой можно верить; клипу с другой пометкой версии — только уверенная. */
    private fun trusted(source: ClipCandidate, found: Compared?): ClipAlignment? =
        found?.alignment?.takeIf { !source.otherVersion || it.score >= SAME_SCORE && it.covered >= SAME_COVERED }

    /** [stream] с найденной картой времени. */
    private fun synced(stream: ClipStream, found: ClipAlignment) =
        stream.copy(segments = found.segments, loose = false, audioSync = true, needsCheck = false)

    /** Клип из кэша так, как его отдаёт [clip]: уже сверенный — сразу с картой времени. */
    private fun prepared(trackId: String, e: Entry): ClipStream {
        val stream = e.stream!!
        val source = e.source!!
        if (!stream.loose) return stream
        val known = memo(trackId, stream.clipVideoId)
        val found = trusted(source, known)
        return when {
            found != null -> synced(stream, found)
            source.plain && known != null -> unshifted(stream) // уже сверяли: другая запись
            else -> stream.copy(needsCheck = source.otherVersion || e.other != null)
        }
    }

    /** Как официальная пара без карты времени: позиция клипа — это позиция трека. */
    private fun unshifted(stream: ClipStream) = stream.copy(loose = false, needsCheck = false)

    override suspend fun align(track: Track, stream: ClipStream): ClipCheck {
        if (!stream.loose) return ClipCheck.Show(stream)
        val id = track.videoId
        return alignLock.withLock {
            val e = entry(id)
            val source = e?.source?.takeIf { it.videoId == stream.clipVideoId }
            val own = if (source == null) null else compare(id, source.videoId, e.sound)
            val match = source?.let { trusted(it, own) }
            if (match != null) return@withLock ClipCheck.Show(synced(stream, match))
            // звук найденного клипа точно другой — может, совпадёт клип с другой пометкой версии
            if (own != null) e?.other?.let { useOther(track, it) }?.let { return@withLock ClipCheck.Show(it) }
            val note = if (own == null) NOT_COMPARED else DIFFERENT
            if (source?.plain == true) return@withLock ClipCheck.Show(unshifted(stream), note)
            // чужая пометка без подтверждения не показывается; свой клип остаётся фоном
            if (source?.otherVersion == true) ClipCheck.Hide(note) else ClipCheck.Show(stream.copy(needsCheck = false), note)
        }
    }

    /** Клип с другой пометкой версии вместо найденного — только если его звук уверенно совпал. */
    private suspend fun useOther(track: Track, other: ClipCandidate): ClipStream? {
        val id = track.videoId
        val known = memo(id, other.videoId)
        // уже сравнивали и не совпал — плеер не спрашиваем
        if (known != null && trusted(other, known) == null) return null
        if (known == null && metered()) return null
        val ok = try {
            withTimeout(timeoutMs) { resolve(Budget(), track, other) }
        } catch (e: TimeoutCancellationException) {
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            null
        } ?: return null
        val match = trusted(other, compare(id, other.videoId, ok.sound)) ?: return null
        store(id, Entry(other, ok.stream, ok.client, clock(), loggedIn(), ok.sound))
        return synced(ok.stream, match)
    }

    /** Сравнение звука песни и клипа, с памятью. null — сравнить не удалось (это не «звук другой»). */
    private suspend fun compare(trackId: String, clipVideoId: String, sound: Sound?): Compared? {
        memo(trackId, clipVideoId)?.let { return it }
        val aligner = aligner ?: return null
        if (metered()) return null // не запоминаем: по Wi-Fi сверим
        val key = alignKey(trackId, clipVideoId)
        // дважды не вышло (сеть, формат) — больше не качаем
        if (sound == null || sound.videoId != clipVideoId || (alignFailures[key] ?: 0) >= ALIGN_TRIES || paused()) return null
        return try {
            val found = withTimeout(ALIGN_TIMEOUT_MS) {
                val url = js.materialize(sound.videoId, sound.format) ?: throw IOException("не удалось расшифровать URL звука")
                val clip = RangeSource(url, mapOf("User-Agent" to sound.userAgent), sound.format.contentLength)
                val song = songAudio(trackId) ?: askSongAudio(trackId) ?: throw IOException("нет ссылки на звук песни")
                Compared(aligner.align(song, clip))
            }
            synchronized(compared) { compared[key] = found }
            found
        } catch (e: TimeoutCancellationException) {
            alignFailed(key)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is HttpStatusException && e.code == 429) noteRefusal()
            alignFailed(key)
        } catch (e: OutOfMemoryError) {
            alignFailed(key)
        }
    }

    private fun alignFailed(key: String): Nothing? {
        alignFailures.merge(key, 1, Int::plus)
        return null
    }

    /** Ссылки на звук песни нет (играет скачанный файл или кэш): один запрос плеера за самой лёгкой дорожкой. */
    private suspend fun askSongAudio(videoId: String): RangeSource? {
        val variant = Clients.variant(Clients.VISIONOS.key)!!
        val call = player.fetch(variant, videoId)
        if (call.http == 429) refused("HTTP 429")
        val p = call.parsed ?: return null
        if (p.status == "LOGIN_REQUIRED" && BOT.containsMatchIn(p.reason.orEmpty())) refused("вы не бот")
        val f = p.formats.takeIf { p.isOk }?.let(ClipFormats::pickSound) ?: return null
        val url = js.materialize(videoId, f) ?: return null
        return RangeSource(url, mapOf("User-Agent" to variant.spec.userAgent), f.contentLength)
    }

    private suspend fun find(track: Track): ClipStream? {
        val id = track.videoId
        val logged = loggedIn()
        val budget = Budget()
        // клип уже был найден (ссылка истекла или отказала) — повторно не ищем
        val previous = entry(id)
        val known = previous?.source
        if (known != null) {
            resolve(budget, track, known)?.let { return remember(id, known, it, logged, previous.other) }
        } else if (track.isVideo) {
            // пользовательское видео: другой клип к нему только разъедется по времени
            val self = ClipCandidate(id)
            resolve(budget, track, self)?.let { return remember(id, self, it, logged) }
        } else {
            // песня играет вместо клипа из выпуска: он известен, спрашивать next и искать незачем.
            // Сдвинут ли он, решит сверка звука
            ReplacedClips.clipOf(id)?.let { clipId ->
                val c = ClipCandidate(clipId, loose = true)
                resolve(budget, track, c)?.let { ok ->
                    val song = track.durationMs
                    val clip = ok.stream.durationMs
                    val same = song != null && clip != null && abs(song - clip) <= ClipTypes.DURATION_TOLERANCE_MS
                    return remember(id, c.copy(plain = same), ok, logged)
                }
            }
            val info = ClipPairs.parse(catalogCall { catalog.watch(id) }, id)
            // в выдаче и на полках длительность бывает не указана — берём из ответа next
            val timed = if (track.durationMs != null) track else track.copy(durationMs = info.selfDurationMs)
            val direct = listOfNotNull(ClipCandidate(id).takeIf { info.selfType in ClipTypes.SELF_VIDEO }, info.pair?.takeIf { !it.loose })
            for (c in direct) resolve(budget, timed, c)?.let { return remember(id, c, it, logged) }
            var hits = if (info.selfType == PODCAST) emptyList() else search(timed, timed.title)
            // по полному названию подходящего нет: пометки в скобках сбивают поиск — ещё раз без них (один раз).
            // Сопоставление остаётся строгим, по полному названию
            val bare = ClipTitles.withoutBrackets(timed.title)
            if (info.selfType != PODCAST && info.pair == null && bare.isNotEmpty() && bare != timed.title.trim() &&
                ClipSearch.pick(timed, hits) == null && ClipSearch.pickLoose(timed, hits).isEmpty()
            ) {
                hits = search(timed, bare)
            }
            ClipSearch.pick(timed, hits)?.let { h ->
                val c = ClipCandidate(h.videoId)
                resolve(budget, timed, c, sameLength = true)?.let { return remember(id, c, it, logged) }
            }
            // точного нет: тот же клип другой длины — сначала официальная пара, потом найденные
            val approximate = listOfNotNull(info.pair?.takeIf { it.loose }) +
                ClipSearch.pickLoose(timed, hits).take(LOOSE_TRIES).map { ClipCandidate(it.videoId, loose = true) }
            // другая пометка версии: только если есть чем проверить звук; одна попытка
            val other = if (aligner == null || metered()) null else ClipSearch.pickOtherVersion(timed, hits).firstOrNull()
                ?.let { ClipCandidate(it.videoId, loose = true, otherVersion = true) }
            for (c in approximate.distinctBy { it.videoId }) resolve(budget, timed, c)?.let { return remember(id, c, it, logged, other) }
            if (other != null) resolve(budget, timed, other)?.let { return remember(id, other, it, logged) }
        }
        store(id, Entry(null, null, null, clock(), logged))
        return null
    }

    private fun remember(id: String, source: ClipCandidate, ok: Attempt.Ok, logged: Boolean, other: ClipCandidate? = null): ClipStream {
        val e = Entry(source, ok.stream, ok.client, clock(), logged, ok.sound, other)
        store(id, e)
        return prepared(id, e)
    }

    private suspend fun search(track: Track, title: String): List<VideoHit> {
        if (track.artists.isEmpty()) return emptyList()
        val response = catalogCall { catalog.searchVideos((track.artistsText + " " + title).trim()) } ?: return emptyList()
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
                accept(key, trackId, source, r.videoFormats, r.formats, r.durationMs, null, r.userAgent)
            } else {
                val variant = Clients.variant(key.removeSuffix(FRESH))!!
                val call = (if (key.endsWith(FRESH)) freshPlayer!! else player).fetch(variant, videoId)
                if (call.http == 429) return Attempt.Refused("HTTP 429")
                val p = call.parsed ?: return Attempt.Failed(call.error ?: "нет ответа")
                when {
                    p.isOk -> accept(key, trackId, source, p.formats, p.formats, p.durationMs, p.expiresInSeconds, variant.spec.userAgent)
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
        key: String, trackId: String, source: ClipCandidate, formats: List<PlayerFormat>, all: List<PlayerFormat>,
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
        val sound = ClipFormats.pickSound(all)?.let { Sound(source.videoId, it, userAgent) }
        return Attempt.Ok(stream, key, sound)
    }

    companion object {
        private const val FRESH = "~"
        private const val PODCAST = "MUSIC_VIDEO_TYPE_PODCAST_EPISODE"
        private const val CACHE_SIZE = 200
        /** Сколько неточных кандидатов из поиска пробуем (первый может оказаться статичной картинкой). */
        private const val LOOSE_TRIES = 3
        /** Насколько уверенно должен совпасть звук у клипа с другой пометкой версии: схожесть и доля песни. */
        const val SAME_SCORE = 0.75f
        const val SAME_COVERED = 0.8f
        private const val DIFFERENT = "другой звук"
        private const val NOT_COMPARED = "сравнить не удалось"
        private const val ALIGN_TRIES = 2
        const val ALIGN_TIMEOUT_MS = 30_000L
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
    /** null — по звуку не сравниваем. */
    decoder: PcmDecoder? = null,
    /** На лимитной сети по звуку не сверяем. На Windows клипы там и так выключены. */
    metered: () -> Boolean = { false },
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
    aligner = decoder?.let { SoundClipAligner(http, it) },
    songAudio = { id -> streams?.cachedInfo(id)?.let { RangeSource(it.url, it.requestHeaders, it.contentLength, expiresAtMs = it.expiresAtMs) } },
    metered = metered,
)
