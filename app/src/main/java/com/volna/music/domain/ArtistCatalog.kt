package com.volna.music.domain

import com.volna.music.data.innertube.InnertubeHttpException
import com.volna.music.domain.model.Album
import com.volna.music.domain.model.AlbumRef
import com.volna.music.domain.model.AlbumSummary
import com.volna.music.domain.model.Artist
import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.text.Collator
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/*
 * «Все треки» артиста: сбор из всех выпусков, дубли и сортировка. Без Compose.
 * Точной даты YouTube Music не отдаёт, поэтому «давность» трека это место его выпуска в списке «новые первыми».
 */

enum class TrackSort(val label: String) { NEWEST("Сначала новые"), OLDEST("Сначала старые"), ALPHABET("По алфавиту") }

/** Трек и его давность: [age] растёт к старым, null — дата неизвестна; [order] — порядок внутри равной давности. */
data class DatedTrack(val track: Track, val age: Double?, val order: Int, val fromSongs: Boolean = false)

/** Всё, что уже известно о треках артиста. */
data class ArtistCatalog(
    val artistName: String = "",
    /** Выпуски, новые первыми. */
    val releases: List<AlbumSummary> = emptyList(),
    val releasesComplete: Boolean = false,
    /** Треки загруженных выпусков по id. */
    val albums: Map<String, List<Track>> = emptyMap(),
    val failed: Set<String> = emptySet(),
    /** Список выпусков получен не полностью. */
    val listFailed: Boolean = false,
    /** Список «Песни» артиста; дополняет выпуски. */
    val songs: List<Track>? = null,
    val songsFailed: Boolean = false,
    /** Годы чужих выпусков, в которых вышли треки из «Песен». */
    val foreignYears: Map<String, Int?> = emptyMap(),
    val finished: Boolean = false,
    /** Сколько первых выпусков загружать; растёт по «Загрузить ещё». */
    val limit: Int = RELEASE_BATCH,
    /** YouTube начал отказывать: дальше не спрашиваем, пока не нажмут «Повторить». */
    val stopped: Boolean = false,
    /** Первая порция уже загружена: «Песни» не пропадают из списка, пока грузится следующая. */
    val settled: Boolean = false,
) {
    val loadedReleases: Int get() = releases.count { it.id in albums }

    /**
     * Треки без дублей. Пока идёт загрузка, берётся только непрерывное начало списка выпусков: так новые строки
     * появляются по порядку, а не вставляются в середину. «Песни» добавляются, когда выпуски загружены.
     */
    fun datedTracks(): List<DatedTrack> {
        val out = ArrayList<DatedTrack>()
        for ((i, release) in releases.withIndex()) {
            val tracks = albums[release.id] ?: if (release.id in failed) continue else break
            for (t in tracks) out += DatedTrack(t.copy(album = t.album ?: AlbumRef(release.id, release.title)), i.toDouble(), out.size)
        }
        if (finished || settled) {
            val index = releases.withIndex().associate { it.value.id to it.index }
            for (t in songs.orEmpty()) out += DatedTrack(t, songAge(t, index), out.size, fromSongs = true)
        }
        return dedupeTracks(out)
    }

    /** Песня не из своих выпусков встаёт сразу после выпусков того же года. */
    private fun songAge(t: Track, index: Map<String, Int>): Double? {
        val album = t.album?.id ?: return null
        index[album]?.let { return it.toDouble() }
        val year = foreignYears[album] ?: return null
        return releases.indexOfLast { (it.year?.toIntOrNull() ?: 0) >= year } + 0.5
    }
}

/** Выпуски грузятся порциями: сотни запросов подряд приводят к блокировке, которая ломает и воспроизведение. */
const val RELEASE_BATCH = 200

/** Ответ, после которого спрашивать дальше вредно: лимит запросов, отказ в доступе или требование входа. */
private fun isRefusal(e: Throwable) =
    e is NotLoggedInException || (e is InnertubeHttpException && (e.code == 401 || e.code == 403 || e.code == 429))

/** Считает отказы подряд; после [limit] запросы прекращаются. */
private class Breaker(private val limit: Int = 5) {
    private var streak = 0
    @Volatile var tripped = false
        private set

    @Synchronized fun success() { streak = 0 }

    @Synchronized fun failure(e: Throwable) {
        streak = if (isRefusal(e)) streak + 1 else 0
        if (streak >= limit) tripped = true
    }

    fun trip() { tripped = true }
}

private val spaces = Regex("[\\s\\u00A0]+")
private fun norm(s: String) = s.replace(spaces, " ").trim().lowercase(Locale.ROOT)

/** Больше давность — старше; неизвестная не считается старше известной. */
private val oldestFirst = compareByDescending<DatedTrack> { it.age ?: -Double.MAX_VALUE }.thenBy { it.order }

/**
 * Убирает дубли: тот же videoId или тот же трек в другом выпуске (название без учёта регистра, артисты,
 * длительность ±2 с). Остаётся самый ранний. «Slowed», «Sped Up», «Remix» отличаются названием и не склеиваются.
 */
fun dedupeTracks(tracks: List<DatedTrack>, downloaded: Set<String> = KeptDownloads.ids()): List<DatedTrack> {
    val ids = HashSet<String>()
    val seen = HashMap<Pair<String, Set<String>>, MutableList<DatedTrack>>()
    val out = ArrayList<DatedTrack>()
    for (d in tracks.sortedWith(oldestFirst)) {
        if (!ids.add(d.track.videoId)) continue
        val key = norm(d.track.title) to d.track.artists.mapTo(HashSet()) { norm(it.name) }
        val same = seen.getOrPut(key) { ArrayList() }
        val ms = d.track.durationMs
        val original = if (ms == null) null else same.firstOrNull { o ->
            // в «Песнях» тот же трек своего альбома бывает клиповой версией с другим videoId; два трека одного выпуска не склеиваем
            (d.fromSongs || o.age != d.age) && o.track.durationMs?.let { abs(it - ms) <= 2000 } == true
        }
        if (original == null) {
            same += d
            out += d
        } else if (d.fromSongs && !original.fromSongs && original.track.isVideo && !d.track.isVideo &&
            original.track.album?.id != null && original.track.album?.id == d.track.album?.id &&
            !keepsDownloadedClip(original.track.videoId, d.track.videoId, downloaded)
        ) {
            // в выпуске стоит клип, а в «Песнях» сама песня того же альбома: берём её без лишних запросов
            val song = original.copy(track = original.track.playingSong(d.track))
            out[out.indexOf(original)] = song
            same[same.indexOf(original)] = song
        }
    }
    return out.sortedBy { it.order }
}

fun sortTracks(tracks: List<DatedTrack>, sort: TrackSort): List<Track> {
    val sorted = when (sort) {
        TrackSort.NEWEST -> tracks.sortedWith(compareBy<DatedTrack> { it.age ?: Double.MAX_VALUE }.thenBy { it.order })
        TrackSort.OLDEST -> tracks.sortedWith(oldestFirst)
        TrackSort.ALPHABET -> {
            val collator = Collator.getInstance(Locale("ru", "RU"))
            tracks.sortedWith { a, b ->
                collator.compare(a.track.title, b.track.title).takeIf { it != 0 }
                    ?: collator.compare(a.track.artistsText, b.track.artistsText)
            }
        }
    }
    return sorted.map { it.track }
}

/** Загруженные каталоги артистов на время работы приложения. */
@Singleton
class ArtistCatalogCache @Inject constructor() {
    class Entry {
        val state = MutableStateFlow(ArtistCatalog())
        val lock = Mutex()
    }

    private val entries = ConcurrentHashMap<String, Entry>()
    fun entry(artistId: String): Entry = entries.getOrPut(artistId) { Entry() }

    /** Вместо клипа заиграла песня: в показанных списках строка получает тот же videoId, что и в плеере. */
    fun replace(old: Track, new: Track) {
        fun List<Track>.swapped() = map { if (it.videoId == old.videoId) it.playingSong(new) else it }
        for (e in entries.values) e.state.update { c ->
            val albums = c.albums.filterValues { l -> l.any { it.videoId == old.videoId } }.mapValues { it.value.swapped() }
            val inSongs = c.songs?.any { it.videoId == old.videoId } == true
            if (albums.isEmpty() && !inSongs) c else c.copy(albums = c.albums + albums, songs = if (inSongs) c.songs?.swapped() else c.songs)
        }
    }
}

private suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}

/**
 * Досылает в [state] то, чего там ещё нет: повторный запуск после отмены или ошибки не перезагружает готовое.
 * Одновременно не больше [PARALLEL] запросов.
 */
class ArtistCatalogLoader(private val music: MusicRepository) {

    suspend fun load(artistId: String, state: MutableStateFlow<ArtistCatalog>) = coroutineScope {
        if (state.value.finished) return@coroutineScope
        state.update { it.copy(listFailed = false, songsFailed = false, stopped = false) }
        val gate = Semaphore(PARALLEL)
        val breaker = Breaker()
        val page = async { attempt { gate.withPermit { music.artist(artistId) } } }
        page.await().getOrNull()?.let { a -> state.update { it.copy(artistName = a.name) } }

        if (!state.value.releasesComplete) listReleases(artistId, state, gate, breaker) { page.await().getOrThrow() }

        // выпуски по порядку, четыре запроса сразу
        val queue = state.value.releases.take(state.value.limit).filter { it.id !in state.value.albums }
        val next = java.util.concurrent.atomic.AtomicInteger()
        List(PARALLEL) {
            launch {
                while (!breaker.tripped) {
                    val release = queue.getOrNull(next.getAndIncrement()) ?: break
                    attempt { gate.withPermit { album(release.id) } }.fold(
                        { album ->
                            breaker.success()
                            state.update { it.copy(albums = it.albums + (release.id to album.tracks), failed = it.failed - release.id) }
                        },
                        { e ->
                            breaker.failure(e)
                            state.update { it.copy(failed = it.failed + release.id) }
                        },
                    )
                }
            }
        }.forEach { it.join() }

        // «Песни» — после выпусков: если YouTube уже отказывает, их не спрашиваем
        if (!breaker.tripped && state.value.songs == null) {
            val list = page.await().fold({ artist -> attempt { songsOf(artist, gate) } }, { Result.failure(it) })
            list.fold(
                { l -> state.update { it.copy(songs = l) } },
                { e ->
                    if (isRefusal(e)) breaker.trip()
                    state.update { it.copy(songsFailed = true) }
                },
            )
        }
        if (!breaker.tripped) loadForeignYears(state, gate, breaker)
        state.update {
            // не запрошенные после остановки выпуски тоже считаются незагруженными
            val left = if (breaker.tripped) it.releases.take(it.limit).map { r -> r.id }.filter { id -> id !in it.albums } else emptyList()
            it.copy(failed = it.failed + left, stopped = breaker.tripped, finished = true, settled = true)
        }
    }

    /** Вместо страницы выпуска может прийти пустая с просьбой войти: это отказ, а не выпуск без треков. */
    private suspend fun album(id: String): Album {
        val album = music.album(id)
        if (album.tracks.isEmpty() && album.title.isBlank()) throw NotLoggedInException()
        return album
    }

    private suspend fun listReleases(
        artistId: String, state: MutableStateFlow<ArtistCatalog>, gate: Semaphore, breaker: Breaker, artist: suspend () -> Artist,
    ) {
        val all = LinkedHashMap<String, AlbumSummary>()
        fun publish(complete: Boolean) = state.update {
            // при повторе не укорачиваем уже показанный список
            if (!complete && all.size <= it.releases.size) it else it.copy(releases = all.values.toList(), releasesComplete = complete)
        }
        val result = attempt {
            var token: String? = null
            var pages = 0
            do {
                val p = gate.withPermit { music.artistReleases(artistId, token) }
                p.items.forEach { all.putIfAbsent(it.id, it) }
                token = p.continuation
                publish(complete = false)
            } while (token != null && ++pages < MAX_PAGES)
            if (all.isEmpty()) releasesFromPage(artist(), gate).forEach { all.putIfAbsent(it.id, it) }
        }
        if (result.isSuccess) {
            publish(complete = true)
        } else {
            // после отказа не ходим и в обход
            if (result.exceptionOrNull()?.let(::isRefusal) == true) breaker.trip()
            if (all.isEmpty() && !breaker.tripped) attempt { releasesFromPage(artist(), gate) }.getOrNull()?.forEach { all.putIfAbsent(it.id, it) }
            publish(complete = false)
            state.update { it.copy(listFailed = true) }
        }
    }

    /** Запасной путь: полки выпусков на странице артиста и их «Ещё». */
    private suspend fun releasesFromPage(artist: Artist, gate: Semaphore): List<AlbumSummary> {
        val out = ArrayList<AlbumSummary>()
        for (section in artist.sections) {
            val shelf = section.items.mapNotNull { (it as? BrowseItem.AlbumItem)?.album }
            if (shelf.isEmpty()) continue
            out += shelf
            val more = section.more ?: continue
            var token: String? = null
            var pages = 0
            do {
                val p = gate.withPermit { music.browsePage(more, token) }
                out += p.items.flatMap { it.items }.mapNotNull { (it as? BrowseItem.AlbumItem)?.album }
                token = p.continuation
            } while (token != null && ++pages < MAX_PAGES)
        }
        return out.distinctBy { it.id }.sortedByDescending { it.year?.toIntOrNull() ?: 0 }
    }

    private suspend fun songsOf(artist: Artist, gate: Semaphore): List<Track> {
        val section = artist.sections.firstOrNull { s -> s.items.isNotEmpty() && s.items.all { it is BrowseItem.TrackItem } }
            ?: return emptyList()
        val shown = section.items.map { (it as BrowseItem.TrackItem).track }
        val playlistId = section.more?.browseId ?: return shown
        val out = ArrayList<Track>()
        var token: String? = null
        var pages = 0
        do {
            val p = gate.withPermit { music.playlist(playlistId, token) }
            out += p.tracks
            token = p.continuation
        } while (token != null && ++pages < MAX_PAGES)
        // список «Песни» бывает без колонки артиста: это треки самого артиста
        val me = listOf(ArtistRef(artist.id, artist.name))
        return out.ifEmpty { shown }.map { if (it.artists.isEmpty()) it.copy(artists = me) else it }
    }

    /** Песни с чужих выпусков: узнаём их год, чтобы они стояли на своём месте по дате. */
    private suspend fun loadForeignYears(state: MutableStateFlow<ArtistCatalog>, gate: Semaphore, breaker: Breaker) = coroutineScope {
        val c = state.value
        val own = c.releases.mapTo(HashSet()) { it.id }
        val known = c.albums.values.flatten().mapTo(HashSet()) { it.videoId }
        c.songs.orEmpty().filter { it.videoId !in known }.mapNotNull { it.album?.id }.distinct()
            .filter { it !in own && it !in c.foreignYears }
            .take(MAX_FOREIGN)
            .forEach { id ->
                launch {
                    gate.withPermit {
                        if (breaker.tripped) return@withPermit
                        attempt { album(id) }.fold(
                            { album ->
                                breaker.success()
                                state.update { it.copy(foreignYears = it.foreignYears + (id to album.year?.toIntOrNull())) }
                            },
                            { breaker.failure(it) },
                        )
                    }
                }
            }
    }

    private companion object {
        const val PARALLEL = 4
        const val MAX_PAGES = 60
        const val MAX_FOREIGN = 100
    }
}
