package com.volna.music.data.stats

import com.volna.music.data.stats.StatsFixtures.at
import com.volna.music.data.stats.StatsFixtures.listen
import com.volna.music.data.stats.StatsFixtures.today
import com.volna.music.data.stats.StatsFixtures.zone
import com.volna.music.domain.AppSettings
import com.volna.music.domain.GenreConsent
import com.volna.music.domain.NetworkMonitor
import com.volna.music.domain.SettingsRepository
import com.volna.music.ui.season.LaunchPrompt
import com.volna.music.ui.season.answerGenres
import com.volna.music.ui.season.nextLaunchPrompt
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.time.LocalDate

/** Жанры из Apple на сохранённых ответах: источник, кэш, очередь, отчёт и вопрос о согласии. Живых запросов нет. */
@OptIn(ExperimentalCoroutinesApi::class)
class GenresTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun fixture(name: String) = javaClass.getResource("/itunes/$name")!!.readText()

    private val requests = mutableListOf<Request>()

    private fun source(code: Int = 200, answer: (HttpUrl) -> String): ItunesGenres {
        val http = OkHttpClient.Builder()
            // cookie приложения до Apple не доходят: источник берёт клиента без CookieJar
            .cookieJar(object : CookieJar {
                override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {}
                override fun loadForRequest(url: HttpUrl) = listOf(Cookie.Builder().name("SID").value("secret").domain(url.host).build())
            })
            .addInterceptor { chain ->
                val r = chain.request()
                requests += r
                Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(code).message("x")
                    .body(answer(r.url).toResponseBody("application/json".toMediaType())).build()
            }.build()
        return ItunesGenres(http, Json, gapMs = 0)
    }

    private fun find(source: ItunesGenres, name: String, titles: List<String> = emptyList()) = runBlocking { source.find(name, titles) }

    @Test fun exactNameOnlyAndOnlyNameIsSent() {
        val s = source { fixture("search-rammstein.json") }
        assertEquals(GenreAnswer.Found("Metal"), find(s, "Rammstein - Topic", listOf("Sonne")))
        val url = requests.single().url
        assertEquals("itunes.apple.com", url.host)
        assertEquals(setOf("term", "entity", "limit", "country"), url.queryParameterNames)
        assertEquals("Rammstein", url.queryParameter("term"))
        assertEquals(setOf("User-Agent", "Accept"), requests.single().headers.names())
    }

    @Test fun otherNamesAreNotTaken() {
        // «Чёрное кино», «пошли в кино» и прочие не в счёт, точный «Кино» один
        assertEquals(GenreAnswer.Found("Rock"), find(source { fixture("search-kino.json") }, "КИНО"))
        // канал с перезаливами: в ответе посторонние артисты
        assertEquals(GenreAnswer.Unknown, find(source { fixture("search-reupload.json") }, "Лучшая музыка 2026"))
        assertEquals("жанр не угадан по чужим именам", 2, requests.size)
        assertEquals(GenreAnswer.Unknown, find(source { fixture("search-kino.json") }, "Release - Topic"))
        assertEquals(GenreAnswer.Unknown, find(source { fixture("search-kino.json") }, "Various Artists"))
        assertEquals(2, requests.size)
    }

    @Test fun namesakesAreToldApartByTracks() {
        val s = source { url -> fixture(if (url.encodedPath == "/lookup") "lookup-miyagi.json" else "search-miyagi.json") }
        assertEquals(GenreAnswer.Found("Hip-Hop/Rap"), find(s, "Miyagi", listOf("Самурай (Official Audio)")))
        val lookup = requests.last().url
        assertEquals("названия прослушанного не уходят", setOf("id", "entity", "limit", "country"), lookup.queryParameterNames)
        // ни один трек не совпал или названий нет: не угадываем
        assertEquals(GenreAnswer.Unknown, find(s, "Miyagi", listOf("Такой песни нет")))
        requests.clear()
        assertEquals(GenreAnswer.Unknown, find(s, "Miyagi"))
        assertEquals(1, requests.size)
    }

    @Test fun failuresAreNotUnknown() {
        assertEquals(GenreAnswer.Retry(limited = true), find(source(403) { "" }, "Кино"))
        assertEquals(GenreAnswer.Retry(limited = true), find(source(429) { "" }, "Кино"))
        assertEquals(GenreAnswer.Retry(limited = false), find(source(503) { "" }, "Кино"))
        assertEquals(GenreAnswer.Retry(limited = false), find(source { "<html>" }, "Кино"))
        assertEquals(GenreAnswer.Retry(limited = false), find(source { throw IOException("нет сети") }, "Кино"))
    }

    @Test fun cacheSurvivesRestartAndUnknownExpiresSooner() = runBlocking {
        var now = 1_000_000_000_000L
        val file = File(tmp.root, "genres.json")
        GenreCache(file) { now }.apply { put("кино", "Rock"); put("никто", null) }
        val again = GenreCache(file) { now }
        assertEquals(mapOf("кино" to "Rock", "никто" to null), again.entries.first().mapValues { it.value.genre })
        assertEquals(setOf("кино", "никто"), again.fresh())
        now += GenreCache.UNKNOWN_TTL_MS + 1
        assertEquals(setOf("кино"), again.fresh())
        now += GenreCache.FOUND_TTL_MS
        assertTrue(again.fresh().isEmpty())
        // перепроверка «не нашла»: прежний жанр остаётся
        again.put("кино", null)
        assertEquals("Rock", again.entries.first()["кино"]!!.genre)
        again.clear()
        assertTrue(!file.exists())
        assertTrue(GenreCache(file) { now }.entries.first().isEmpty())
    }

    // ───────── очередь ─────────

    private class Settings(start: AppSettings) : SettingsRepository {
        override val settings = MutableStateFlow(start)
        override suspend fun update(transform: (AppSettings) -> AppSettings) { settings.value = transform(settings.value) }
    }

    private class Net : NetworkMonitor {
        override val isOnline = MutableStateFlow(true)
        override val isWifi = MutableStateFlow(true)
    }

    private fun artist(name: String) = listOf(StatsArtist(null, name))

    private val queueListens = listOf(
        listen("a", 1, 60_000, artist("Мало"), title = "A"),
        listen("b", 2, 180_000, artist("Много"), title = "B"),
        listen("c", 3, 100_000, artist("Средне"), title = "C"),
        listen("d", 4, 3_000_000, artist("Подкаст"), durationMs = 3_600_000),
    )

    @Test fun queueStartsWithMostListened() {
        assertEquals(listOf("Много", "Средне", "Мало"), genreQueue(queueListens, emptySet()).map { it.name })
        assertEquals(listOf("Много", "Мало"), genreQueue(queueListens, setOf("средне")).map { it.name })
    }

    private fun TestScope.service(settings: Settings, net: Net, asked: MutableList<String>, answer: (String) -> GenreAnswer = { GenreAnswer.Found("Rock") }) =
        GenreService(
            { queueListens }, MutableStateFlow(4), settings, net, { a, _ -> asked += a; answer(a) },
            GenreCache(File(tmp.root, "queue.json")), backgroundScope, startDelayMs = 30_000, gapMs = 4_000,
        )

    /** Кэш читается и пишется на настоящем диске: виртуальные часы его не ждут. */
    private fun TestScope.step(ms: Long = 0) {
        advanceTimeBy(ms)
        repeat(20) { runCurrent(); Thread.sleep(10) }
    }

    @Test fun nothingIsSentWithoutYes() = runTest {
        val settings = Settings(AppSettings())
        val asked = mutableListOf<String>()
        val service = service(settings, Net(), asked)
        service.start()
        step(3_600_000)
        assertTrue("не спрашивали", asked.isEmpty())
        settings.update { answerGenres(it, false) }
        step(3_600_000)
        assertTrue("после «нет»", asked.isEmpty())
        assertNull(service.lookup.first())
    }

    @Test fun yesStartsSlowQueueAndNoStopsIt() = runTest {
        val settings = Settings(AppSettings(genreConsent = GenreConsent.YES))
        val asked = mutableListOf<String>()
        service(settings, Net(), asked).start()
        step(29_000)
        assertTrue("не при запуске", asked.isEmpty())
        step(1_001)
        assertEquals(listOf("Много"), asked)
        step(4_001)
        assertEquals(listOf("Много", "Средне"), asked)
        settings.update { answerGenres(it, false) }
        step(3_600_000)
        assertEquals("выключение останавливает очередь", 2, asked.size)
        settings.update { answerGenres(it, true) }
        step(1)
        assertEquals(listOf("Много", "Средне", "Мало"), asked)
    }

    @Test fun resettingStatsStopsTheOldQueueAndItsAnswerIsNotCached() = runTest {
        var listens = queueListens
        val asked = mutableListOf<String>()
        val late = kotlinx.coroutines.CompletableDeferred<GenreAnswer>()
        val cache = GenreCache(File(tmp.root, "reset.json"))
        val service = GenreService(
            { listens }, MutableStateFlow(4), Settings(AppSettings(genreConsent = GenreConsent.YES)), Net(),
            { a, _ -> asked += a; if (a == "Средне") late.await() else GenreAnswer.Found("Rock") },
            cache, backgroundScope, startDelayMs = 30_000, gapMs = 4_000,
        )
        service.start()
        step(30_001)
        step(4_001)
        assertEquals(listOf("Много", "Средне"), asked)
        listens = emptyList() // статистику сбросили
        service.forget()
        late.complete(GenreAnswer.Found("Rock"))
        step(3_600_000)
        assertEquals("по удалённым прослушиваниям больше не спрашиваем", listOf("Много", "Средне"), asked)
        assertTrue("в кэше имён не осталось", cache.fresh().isEmpty())
    }

    @Test fun limitPausesAndRetries() = runTest {
        val asked = mutableListOf<String>()
        var limited = true
        service(Settings(AppSettings(genreConsent = GenreConsent.YES)), Net(), asked) {
            if (limited) GenreAnswer.Retry(limited = true) else GenreAnswer.Unknown
        }.start()
        step(30_001)
        assertEquals(1, asked.size)
        step(GenreService.LIMITED_PAUSE_MS - 1_000)
        assertEquals("пауза после 403/429", 1, asked.size)
        limited = false
        step(1_001)
        assertEquals(listOf("Много", "Много"), asked)
    }

    @Test fun mobileDataSaverWaitsForWifi() = runTest {
        val net = Net().apply { isWifi.value = false }
        val asked = mutableListOf<String>()
        service(Settings(AppSettings(genreConsent = GenreConsent.YES, dataSaverMobile = true)), net, asked).start()
        step(3_600_000)
        assertTrue(asked.isEmpty())
        net.isWifi.value = true
        step(1)
        assertEquals(listOf("Много"), asked)
    }

    // ───────── отчёт ─────────

    private val d1 = LocalDate.of(2026, 12, 1)
    private fun report(listens: List<ListenRecord>, genres: Map<String, String?>?) =
        StatsAggregator.aggregate(StatsPeriod.current(PeriodKind.MONTH, today), listens, emptyList(), zone, today, genres = genres)

    @Test fun genresByArtistsWithoutDoubling() {
        val listens = listOf(
            // старая запись с угаданным тегом: жанр берётся от артиста, тег не считается
            listen("a", at(d1), 100_000, artist("Кино"), tags = listOf("genre:pop")),
            // двое артистов — время одно, жанр первого известного
            listen("b", at(d1), 60_000, listOf(StatsArtist(null, "Никто"), StatsArtist("id", "Miyagi - Topic"), StatsArtist(null, "Кино"))),
            listen("c", at(d1), 30_000, artist("Ещё не спрошен")),
            listen("d", at(d1), 10_000, artist("Никто")),
        )
        val r = report(listens, mapOf("кино" to "Rock", "miyagi" to "Hip-Hop/Rap", "никто" to null))
        assertEquals(listOf("Рок" to 100_000L, "Хип-хоп" to 60_000L), r.topGenres.map { it.label to it.playedMs })
        assertEquals(160_000, r.genreCoveredMs)
        assertEquals(30_000, r.genrePendingMs)
        assertEquals(200_000, r.totalPlayedMs)
        val off = report(listens, null)
        assertTrue(!off.genresEnabled && off.topGenres.isEmpty())
        assertEquals("Неизвестный жанр Apple", GenreNames.label("Неизвестный жанр Apple"))
    }

    // ───────── вопрос о согласии ─────────

    private val summer = LocalDate.of(2027, 6, 1)
    private val updated = AppSettings(onboardingDone = true, tourDone = true)

    @Test fun askedOnceForNewAndUpdatedAndAfterNewYear() {
        assertNull("новому — после знакомства", nextLaunchPrompt(AppSettings(), summer))
        assertEquals(LaunchPrompt.Genres, nextLaunchPrompt(updated, summer))
        assertNull(nextLaunchPrompt(updated, summer, deferred = true))
        assertEquals("сначала новогоднее", LaunchPrompt.NewYear, nextLaunchPrompt(updated, today))
        assertEquals(LaunchPrompt.Genres, nextLaunchPrompt(updated.copy(newYearAsked = true), today))
        for (answer in listOf(true, false)) assertNull(nextLaunchPrompt(answerGenres(updated, answer), summer))
    }

    @Test fun closingIsNotConsentAndAskedAtMostTwice() {
        var s = updated
        repeat(2) {
            assertEquals(LaunchPrompt.Genres, nextLaunchPrompt(s, summer))
            s = s.copy(genreAsks = s.genreAsks + 1) // показали и закрыли без ответа
        }
        assertNull(nextLaunchPrompt(s, summer))
        assertEquals(GenreConsent.NOT_ASKED, s.genreConsent)
    }
}
