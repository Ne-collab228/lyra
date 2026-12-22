package com.volna.music.wave

import com.volna.music.data.innertube.InnertubeClient
import com.volna.music.data.innertube.InnertubeConfig
import com.volna.music.data.innertube.InnertubeMusicRepository
import com.volna.music.domain.*
import com.volna.music.domain.model.*
import com.volna.music.wave.core.StreamKind
import com.volna.music.wave.store.InMemoryWaveStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * Оценка «в стиле ли незнакомые треки» на НАСТОЯЩИХ радио YouTube Music (гость, без аккаунта). В обычном прогоне пропускается:
 *   VOLNA_WAVE_EVAL=1 ./gradlew :app:testDebugUnitTest --tests '*WaveStyleEvalTest*'
 * Ответы YouTube записываются в каталог VOLNA_WAVE_EVAL_CACHE (по умолчанию app/build/wave-eval-cache): повторный прогон и сравнение
 * версий волны идут на одних и тех же радио. Отчёт — app/build/wave-style-eval.txt. Переменные: VOLNA_WAVE_EVAL_SEEDS (4), _TRACKS (40),
 * _ONLY (имена сценариев через запятую), _MODE (FAVORITE), _OFFLINE=1 (только записанное), _GAP_MS (15000 — пауза между запросами к YouTube).
 *
 * Лайки и эталон стиля — `wave-eval/scenarios.json`: лайки взяты из публичных плейлистов и поиска; эталон — артисты, встретившиеся минимум
 * в двух ДРУГИХ жанровых плейлистах (плейлисты-источники лайков исключены). «Мне нравится» заменяет радио публичного плейлиста (RDAMPL<id>).
 *
 * Трек «в стиле», если его артист есть в эталоне, а если нет — если в радио САМОГО трека не меньше [REVERSE_MIN] треков артистов эталона.
 * Эталон движку недоступен. «Обратное радио» — тоже данные YouTube, поэтому не совсем независимо от прямых радио, по которым движок выбирает
 * (в отчёте — доля треков, оценённых этим способом).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WaveStyleEvalTest {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private fun env(n: String) = System.getenv("VOLNA_WAVE_EVAL$n")

    // ───── YouTube с записью ─────

    /** Записывает ответы на диск; к YouTube — не чаще раза в [minGapMs]; на 403/429 (лимит) — долгая пауза, без обхода. */
    private class Recorder(val dir: File, val offline: Boolean, val minGapMs: Long = System.getenv("VOLNA_WAVE_EVAL_GAP_MS")?.toLong() ?: 15_000) : Interceptor {
        private var last = 0L
        var live = 0; private set
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            val raw = Buffer().also { req.body?.writeTo(it) }.readUtf8()
            val body = JsonObject(Json.parseToJsonElement(raw.ifEmpty { "{}" }).jsonObject.filterKeys { it != "context" }.toSortedMap())
            val key = req.url.encodedPath.substringAfterLast('/') + body + (req.url.queryParameter("continuation") ?: "")
            val f = File(dir, MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) } + ".json")
            val type = "application/json".toMediaType()
            fun reply(s: String) = Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(s.toResponseBody(type)).build()
            if (f.exists()) return reply(f.readText())
            if (offline) throw IOException("нет в записи")
            for (attempt in 0 until 12) {
                val wait = last + minGapMs - System.currentTimeMillis()
                if (wait > 0) Thread.sleep(wait)
                last = System.currentTimeMillis()
                live++
                val r = chain.proceed(req)
                if (r.isSuccessful) { val s = r.body.string(); f.writeText(s); return reply(s) }
                if (r.code != 403 && r.code != 429) return r
                r.close()
                println("YouTube ограничил запросы (${chain.request().url.encodedPath}), пауза 10 мин"); System.out.flush()
                Thread.sleep(600_000)
            }
            throw IOException("YouTube ограничил запросы")
        }
    }

    private object Guest : AuthRepository {
        override val state: StateFlow<AuthState> = MutableStateFlow(AuthState.Guest)
        override suspend fun completeLogin(cookies: String) = Unit
        override suspend fun logout() = Unit
        override suspend fun availableAccounts() = emptyList<Account>()
        override suspend fun selectAccount(account: Account) = Unit
        override suspend fun authHeaders(origin: String) = mapOf("Origin" to origin)
        override suspend fun visitorData() = ""
    }

    private class Scenario(val name: String, val likes: List<Track>, val mix: List<Pair<String, Int>>, val taste: List<String>, val strays: List<String>)

    /**
     * Репозиторий сценария: лайки — из сценария, радио — настоящие. Запрос блокирует поток: часы теста виртуальные, таймауты движка не сработают.
     */
    private inner class EvalRepo(val yt: MusicRepository, val sc: Scenario) : MusicRepository by yt {
        val calls = LinkedHashMap<String, Int>()
        private val likedIds = sc.likes.map { it.videoId }.toHashSet()
        private fun hit(n: String) { calls.merge(n, 1, Int::plus) }
        private fun mark(p: Page<Track>) = p.copy(items = p.items.map { if (it.videoId in likedIds) it.copy(likeStatus = LikeStatus.LIKE) else it })
        val total get() = calls.values.sum()

        /** Источники радио «Мне нравится»: плейлисты с весами; нет — вперемешку радио самих лайков. */
        private val mixSources: List<Pair<(suspend (String?) -> Page<Track>), Int>> =
            if (sc.mix.isEmpty()) sc.likes.take(4).map { t -> src(t.videoId, null) to 1 }
            else sc.mix.flatMap { (id, w) -> if (id == "@strays") sc.strays.take(3).map { src(it, null) to w } else listOf(src(null, "RDAMPL$id") to w * (if (sc.mix.any { it.first == "@strays" }) 3 else 1)) }
        private fun src(vid: String?, pl: String?): suspend (String?) -> Page<Track> =
            { c -> if (c == null) yt.radio(vid, pl ?: "RDAMVM$vid", null) else yt.radio(null, null, c) }
        private val mixPages = ArrayList<List<Page<Track>?>>()

        private suspend fun mixPage(n: Int): Page<Track> {
            while (mixPages.size <= n) {
                val prev = mixPages.lastOrNull()
                mixPages += mixSources.mapIndexed { i, (f, _) -> if (prev == null) f(null) else prev[i]?.continuation?.let { f(it) } }
            }
            val its = mixPages[n].map { it?.items.orEmpty().iterator() }
            val out = ArrayList<Track>()
            while (out.size < 50 && its.any { it.hasNext() }) for ((i, it) in its.withIndex()) repeat(mixSources[i].second) { _ -> if (it.hasNext()) out += it.next() }
            return Page(out.distinctBy { it.videoId }, if (n < 4 && out.isNotEmpty()) "MIX|${n + 1}" else null)
        }

        override suspend fun radio(videoId: String?, playlistId: String?, continuation: String?): Page<Track> = runBlocking {
            when {
                continuation != null -> { hit("продолжение"); mark(if (continuation.startsWith("MIX|")) mixPage(continuation.removePrefix("MIX|").toInt()) else yt.radio(null, null, continuation)) }
                playlistId == "RDAMPLLM" -> { hit("радио лайков"); mark(mixPage(0)) }
                else -> { hit("радио"); mark(yt.radio(videoId, playlistId, null)) }
            }
        }
        override suspend fun likedSongs(continuation: String?) = Page(sc.likes.map { it.copy(likeStatus = LikeStatus.LIKE) })
        override suspend fun history(): List<Section> = emptyList()
        override suspend fun libraryArtists(): List<ArtistSummary> = emptyList()
        override suspend fun artist(id: String) = runBlocking { hit("артист"); yt.artist(id) }
        override suspend fun home(continuation: String?) = runBlocking { hit("прочее"); yt.home(continuation) }
        override suspend fun charts() = runBlocking { hit("прочее"); yt.charts() }
        override suspend fun newReleases() = runBlocking { hit("прочее"); yt.newReleases() }
        override suspend fun moodsAndGenres() = runBlocking { hit("прочее"); yt.moodsAndGenres() }
        override suspend fun browse(endpoint: BrowseEndpoint) = runBlocking { hit("прочее"); yt.browse(endpoint) }
        override suspend fun playlist(id: String, continuation: String?) = runBlocking { hit("прочее"); yt.playlist(id, continuation) }
        override suspend fun album(id: String) = runBlocking { hit("прочее"); yt.album(id) }
    }

    // ───── судья ─────

    private inner class Judge(val yt: MusicRepository, val ref: Set<String>) {
        private val memo = HashMap<String, Boolean>()
        var byArtist = 0; var byRadio = 0; var unknown = 0
        fun reverse(id: String): Double? = runCatching { runBlocking { yt.radio(id, "RDAMVM$id", null).items } }.getOrNull()
            ?.filter { it.videoId != id }?.takeIf { it.isNotEmpty() }?.let { l -> l.count { t -> t.artists.any { it.id in ref } }.toDouble() / l.size }
        fun inStyle(t: Track): Boolean = memo.getOrPut(t.videoId) {
            if (t.artists.any { it.id in ref }) { byArtist++; true } else {
                val r = reverse(t.videoId)
                if (r == null) { unknown++; false } else { byRadio++; r >= REVERSE_MIN }
            }
        }
    }

    // ───── прогон ─────

    private class Row(val t: Track, val liked: Boolean, val ok: Boolean, val key: String?)
    private class RunOut(val rows: List<Row>, val startCalls: Int, val calls: Map<String, Int>, val hours: Double, val levels: String)

    private fun simulate(sc: Scenario, yt: MusicRepository, judge: Judge, seed: Int, n: Int, mode: WaveCharacter): RunOut {
        var res: RunOut? = null
        runTest(timeout = kotlin.time.Duration.INFINITE) {
            val clock = longArrayOf(1_800_000_000_000L)
            val repo = EvalRepo(yt, sc)
            val engine = WaveEngineImpl(repo, FakeDownloads(), FakeNetwork(), PlaybackEventBusImpl(), InMemoryWaveStore(), WaveConfig(), backgroundScope, { clock[0] }, Random(seed))
            engine.importFromAccount(); testScheduler.runCurrent()
            clock[0] += 3_600_000
            val out = ArrayList(engine.start(WaveSeed.MyWave, WaveSettings(character = mode)))
            testScheduler.runCurrent()
            val startCalls = repo.total
            val rnd = Random(seed * 7919 + 13)
            val likes = sc.likes.map { it.videoId }.toHashSet()
            val rows = ArrayList<Row>()
            val src = QueueSource.Wave(WaveSeed.MyWave)
            var ms = 0L
            for (i in 0 until n) {
                val t = if (i < out.size) out[i] else engine.next(1).firstOrNull() ?: break
                val ok = t.videoId in likes || judge.inStyle(t)
                rows += Row(t, t.videoId in likes, ok, engine.sequenceForTest().lastOrNull { it.videoId == t.videoId }?.seedKey)
                engine.handleEvent(PlaybackEvent.Started(t, src, clock[0]))
                val dur = t.durationMs ?: 150_000L
                // слушатель: своё дослушивает (изредка пропуск), чужое в половине случаев рано пропускает, в половине — играет фоном до конца
                val skip = rnd.nextDouble() < (if (ok) 0.1 else 0.5)
                val pos = if (skip) 6_000L else dur
                clock[0] += pos; ms += pos
                if (skip) engine.handleEvent(PlaybackEvent.Skipped(t, src, pos, dur, clock[0])) else engine.handleEvent(PlaybackEvent.Completed(t, src, dur, clock[0]))
                testScheduler.runCurrent()
            }
            res = RunOut(rows, startCalls, repo.calls, ms / 3_600_000.0, engine.levelCounts.joinToString("/"))
        }
        return res!!
    }

    private fun f(x: Double) = String.format(Locale.US, "%.0f%%", x * 100)
    private fun f1(x: Double) = String.format(Locale.US, "%.1f", x)
    private fun tr(o: JsonObject) = Track(o["id"]!!.jsonPrimitive.content, o["t"]!!.jsonPrimitive.content,
        o["a"]!!.jsonArray.map { ArtistRef(it.jsonArray[0].jsonPrimitive.content, it.jsonArray[1].jsonPrimitive.content) }, durationMs = 150_000)

    @Test fun unfamiliarTracksAreInStyle() {
        assumeTrue("Оценка на живом YouTube выключена (VOLNA_WAVE_EVAL=1)", env("") == "1")
        val fx = json.parseToJsonElement(javaClass.getResource("/wave-eval/scenarios.json")!!.readText()).jsonObject
        val refs = fx["refs"]!!.jsonObject.mapValues { (_, v) -> v.jsonArray.map { it.jsonPrimitive.content }.toSet() }
        val dir = File(env("_CACHE") ?: "build/wave-eval-cache").also { it.mkdirs() }
        val rec = Recorder(dir, env("_OFFLINE") == "1")
        val http = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).addInterceptor(rec).build()
        val yt = InnertubeMusicRepository(InnertubeClient(http, json, Guest, InnertubeConfig(gl = "RU", maxAttempts = 1)), Guest)
        val seeds = env("_SEEDS")?.toInt() ?: 4
        val n = env("_TRACKS")?.toInt() ?: 40
        val only = env("_ONLY")?.split(",")
        val mode = WaveCharacter.valueOf(env("_MODE") ?: "FAVORITE")
        val sb = StringBuilder("Режим $mode, $n треков, прогонов $seeds\n")
        val detail = StringBuilder()
        for (so in fx["scenarios"]!!.jsonArray.map { it.jsonObject }) {
            val likes = so["likes"]!!.jsonArray.map { it.jsonObject }
            val sc = Scenario(so["name"]!!.jsonPrimitive.content, likes.map(::tr), so["mix"]!!.jsonArray.map { it.jsonArray[0].jsonPrimitive.content to it.jsonArray[1].jsonPrimitive.int },
                so["taste"]!!.jsonArray.map { it.jsonPrimitive.content }, likes.filter { it["g"]!!.jsonPrimitive.content == "other" }.map { it["id"]!!.jsonPrimitive.content })
            if (only != null && sc.name !in only) continue
            val judge = Judge(yt, sc.taste.flatMap { refs.getValue(it) }.toSet())
            val runs = (1..seeds).map { simulate(sc, yt, judge, it, n, mode) }
            val new = runs.map { r -> r.rows.filter { !it.liked } }
            val share = new.map { l -> if (l.isEmpty()) 1.0 else l.count { it.ok } / l.size.toDouble() }
            val all = new.flatten()
            sb.append("── ${sc.name}: незнакомые в стиле ${f(all.count { it.ok } / all.size.coerceAtLeast(1).toDouble())} (по прогонам ${share.joinToString(" ") { f(it) }}); ")
            sb.append("незнакомых ${f(all.size / runs.sumOf { it.rows.size }.toDouble())}; чужих в час ${f1(all.count { !it.ok } / runs.sumOf { it.hours })}; треков ${runs.map { it.rows.size }}\n")
            val streak = runs.map { r -> var m = 0; var c = 0; for (x in r.rows) { if (!x.ok) { c++; m = maxOf(m, c) } else c = 0 }; m }
            sb.append("   чужих подряд максимум $streak; запросов на старте ${runs.map { it.startCalls }}, всего в час ${f1(runs.sumOf { it.calls.values.sum() } / runs.sumOf { it.hours })}; уровни ${runs.map { it.levels }}\n")
            sb.append("   по видам потоков: " + all.groupBy { StreamKind.ofKey(it.key) }.entries.joinToString("; ") { (k, l) -> "$k ${l.count { it.ok }}/${l.size}" } + "\n")
            sb.append("   судья: по артисту ${judge.byArtist}, по обратному радио ${judge.byRadio}, неизвестно ${judge.unknown}\n")
            for ((i, r) in runs.withIndex()) {
                detail.append("\n### ${sc.name} прогон ${i + 1} ${r.calls}\n")
                for (x in r.rows) detail.append((if (x.liked) "♥ " else if (x.ok) "+ " else "− ") + x.t.title + " — " + x.t.artistsText + "  [" + x.key + " " + (sc.likes.firstOrNull { it.videoId == x.key?.substringAfter(':') }?.title ?: "") + "]\n")
            }
            println(sb); System.out.flush()
            File("build").mkdirs(); File("build/wave-style-eval.txt").writeText(sb.toString() + detail)
        }
        println("Живых запросов к YouTube: ${rec.live}")
    }

    /** Проверка судьи: обратное радио треков артистов эталона (их самих из эталона убираем) и треков чужих жанров. */
    @Test fun judgeCalibration() {
        assumeTrue("Оценка на живом YouTube выключена (VOLNA_WAVE_EVAL=1)", env("") == "1")
        val fx = json.parseToJsonElement(javaClass.getResource("/wave-eval/scenarios.json")!!.readText()).jsonObject
        val dir = File(env("_CACHE") ?: "build/wave-eval-cache").also { it.mkdirs() }
        val http = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).addInterceptor(Recorder(dir, env("_OFFLINE") == "1")).build()
        val yt = InnertubeMusicRepository(InnertubeClient(http, json, Guest, InnertubeConfig(gl = "RU", maxAttempts = 1)), Guest)
        val ref = fx["refs"]!!.jsonObject["phonk"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet()
        val sc = fx["scenarios"]!!.jsonArray.map { it.jsonObject }
        val likes = sc.filter { it["name"]!!.jsonPrimitive.content in setOf("phonk80", "two-tastes") }.flatMap { it["likes"]!!.jsonArray.map { t -> t.jsonObject } }.distinctBy { it["id"] }
        val sb = StringBuilder("Судья: доля обратного радио с артистами эталона (порог $REVERSE_MIN)\n")
        for (g in listOf("phonk", "other", "rock")) {
            val v = likes.filter { it["g"]!!.jsonPrimitive.content == g }.take(24).mapNotNull { o ->
                val t = tr(o); Judge(yt, ref - t.artists.mapNotNull { it.id }.toSet()).reverse(t.videoId)?.let { t.title to it }
            }
            sb.append("$g: ≥ порога ${v.count { it.second >= REVERSE_MIN }} из ${v.size}: " + v.sortedBy { it.second }.joinToString { "${it.first.take(18)} ${f(it.second)}" } + "\n")
        }
        println(sb); File("build/wave-style-judge.txt").writeText(sb.toString())
    }

    private companion object { const val REVERSE_MIN = 0.4 }
}
