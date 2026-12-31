package com.volna.music.data.stats

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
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
import java.text.Normalizer
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Имена артистов и названия треков в виде, пригодном для точного сравнения. */
object ArtistNames {
    private val topic = Regex("\\s+-\\s+topic\\s*$", RegexOption.IGNORE_CASE)
    private val brackets = Regex("\\([^)]*\\)|\\[[^]]*]")

    /** Не артисты: по ним не спрашиваем. */
    private val generic = setOf("variousartists", "разныеисполнители", "unknown", "unknownartist", "неизвестныйисполнитель", "release", "music", "музыка")

    /** Имя для запроса: без служебного « - Topic». */
    fun query(name: String): String = name.replace(topic, "").trim()

    private fun letters(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFC).lowercase().replace('ё', 'е').filter { it.isLetterOrDigit() }

    /** Ключ сравнения и кэша; пустая строка — по такому имени жанр не ищется. */
    fun key(name: String): String = letters(query(name)).takeUnless { it in generic }.orEmpty()

    /** Варианты названия трека: без скобок, а «Артист - Песня» ещё и без первой части. */
    fun titles(title: String): List<String> {
        val t = title.replace(brackets, " ")
        return listOf(t, t.substringAfter(" - ", "")).map(::letters).filter { it.isNotEmpty() }
    }
}

/** Жанры из списка Apple по-русски; незнакомый показывается как есть. */
object GenreNames {
    private val labels = mapOf(
        "Hip-Hop/Rap" to "Хип-хоп", "Hip-Hop" to "Хип-хоп", "Rap" to "Хип-хоп", "Rock" to "Рок", "Metal" to "Метал",
        "Pop" to "Поп", "Pop/Rock" to "Поп-рок", "Electronic" to "Электроника", "Electronica" to "Электроника", "Dance" to "Танцевальная",
        "House" to "Хаус", "Techno" to "Техно", "R&B/Soul" to "R&B", "Soundtrack" to "Саундтрек", "K-Pop" to "K-pop",
        "J-Pop" to "J-pop", "Classical" to "Классика", "Alternative" to "Альтернатива", "Alternative Rap" to "Хип-хоп",
        "Jazz" to "Джаз", "Blues" to "Блюз", "Country" to "Кантри", "Reggae" to "Регги", "New Age" to "Нью-эйдж",
        "Latin" to "Латино", "Latin Urban" to "Латино", "Singer/Songwriter" to "Авторская песня", "World" to "Этническая",
        "Folk" to "Фолк", "Instrumental" to "Инструментальная", "Easy Listening" to "Лёгкая музыка", "Anime" to "Аниме",
        "Children's Music" to "Детская", "Holiday" to "Праздничная", "Russian" to "Русская эстрада", "Russian Chanson" to "Шансон",
        "Vocal" to "Вокал", "Indie Rock" to "Инди-рок", "Indie Pop" to "Инди-поп", "Punk" to "Панк", "Hard Rock" to "Хард-рок",
        "Trance" to "Транс", "Dubstep" to "Дабстеп", "Christian" to "Христианская", "Opera" to "Опера",
    )

    fun label(apple: String): String = labels[apple] ?: apple
}

sealed interface GenreAnswer {
    data class Found(val genre: String) : GenreAnswer

    /** Apple ответил, но жанр определить нельзя: такого артиста нет или однофамильцы расходятся. */
    data object Unknown : GenreAnswer

    /** Временный сбой. [limited] — 403/429: просят реже. */
    data class Retry(val limited: Boolean) : GenreAnswer
}

fun interface GenreSource {
    /** [titles] — прослушанные треки артиста; наружу они не уходят, по ним различаются однофамильцы. */
    suspend fun find(artist: String, titles: List<String>): GenreAnswer
}

/**
 * Открытый поиск Apple (iTunes Search). Уходит только имя артиста (для однофамильцев — ещё их номера в каталоге самой
 * Apple): отдельный клиент без cookie, без идентификаторов и языка интерфейса.
 */
class ItunesGenres(
    http: OkHttpClient,
    private val json: Json,
    private val base: String = "https://itunes.apple.com",
    private val gapMs: Long = GAP_MS,
) : GenreSource {
    private val client = http.newBuilder().cookieJar(CookieJar.NO_COOKIES).callTimeout(20, TimeUnit.SECONDS).build()

    override suspend fun find(artist: String, titles: List<String>): GenreAnswer {
        val name = ArtistNames.query(artist)
        val key = ArtistNames.key(name)
        if (key.isEmpty()) return GenreAnswer.Unknown
        return try {
            val found = get("search", "term" to name, "entity" to "musicArtist", "limit" to "10")
            val exact = found.filter { it.str("artistName")?.let(ArtistNames::key) == key && it.str("primaryGenreName") != null }
            when {
                exact.isEmpty() -> GenreAnswer.Unknown
                exact.distinctBy { GenreNames.label(it.str("primaryGenreName")!!) }.size == 1 -> GenreAnswer.Found(exact[0].str("primaryGenreName")!!)
                else -> byTracks(exact, titles)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Limited) {
            GenreAnswer.Retry(limited = true)
        } catch (e: Exception) {
            GenreAnswer.Retry(limited = false)
        }
    }

    /** Однофамильцы с разными жанрами: чей трек слушали, того и жанр. */
    private suspend fun byTracks(artists: List<JsonObject>, titles: List<String>): GenreAnswer {
        val heard = titles.flatMapTo(HashSet()) { ArtistNames.titles(it) }
        if (heard.isEmpty()) return GenreAnswer.Unknown
        delay(gapMs)
        val genres = artists.associate { it.str("artistId") to it.str("primaryGenreName")!! }
        val matched = get("lookup", "id" to genres.keys.filterNotNull().joinToString(","), "entity" to "song", "limit" to "200")
            .filter { r -> r.str("trackName")?.let { t -> ArtistNames.titles(t).any { it in heard } } == true }
            .mapNotNull { genres[it.str("artistId")] }
            .distinctBy(GenreNames::label)
        return matched.singleOrNull()?.let { GenreAnswer.Found(it) } ?: GenreAnswer.Unknown
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private class Limited : IOException()

    private suspend fun get(path: String, vararg params: Pair<String, String>): List<JsonObject> {
        val url = "$base/$path".toHttpUrl().newBuilder().apply {
            params.forEach { (k, v) -> addQueryParameter(k, v) }
            addQueryParameter("country", "KZ")
        }.build()
        val request = Request.Builder().url(url).header("User-Agent", "Lyra").header("Accept", "application/json").build()
        val body = fetch(client.newCall(request))
        val root = json.parseToJsonElement(body) as JsonObject
        return (root["results"] as JsonArray).mapNotNull { it as? JsonObject }
    }

    private suspend fun fetch(call: Call): String = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(e) }
            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use {
                        if (it.code == 403 || it.code == 429) throw Limited()
                        if (!it.isSuccessful) throw IOException("iTunes: ${it.code}")
                        val body = it.body.string()
                        if (cont.isActive) cont.resume(body)
                    }
                } catch (e: Exception) {
                    if (cont.isActive) cont.resumeWithException(e)
                }
            }
        })
    }

    companion object {
        /** Пауза между запросами: Apple разрешает около 20 в минуту, держимся ниже. */
        const val GAP_MS = 4_000L
    }
}
