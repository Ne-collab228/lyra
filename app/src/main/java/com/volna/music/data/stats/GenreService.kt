package com.volna.music.data.stats

import com.volna.music.domain.GenreConsent
import com.volna.music.domain.NetworkMonitor
import com.volna.music.domain.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Артист, по которому надо спросить жанр. */
data class GenreTask(val key: String, val name: String, val titles: List<String>)

/** Треки длиннее — подкасты и многочасовые сборники: на жанр не влияют. */
const val GENRE_MAX_TRACK_MS = 30 * 60_000L

/** Очередь запросов: ещё не известные артисты, сначала с наибольшим временем прослушивания. */
fun genreQueue(listens: List<ListenRecord>, fresh: Set<String>): List<GenreTask> {
    class Acc(val name: String) { var ms = 0L; val titles = LinkedHashSet<String>() }
    val artists = LinkedHashMap<String, Acc>()
    for (l in listens) {
        if (l.durationMs > GENRE_MAX_TRACK_MS) continue
        for (a in l.artists) {
            val key = ArtistNames.key(a.name)
            if (key.isEmpty() || key in fresh) continue
            val acc = artists.getOrPut(key) { Acc(a.name) }
            acc.ms += l.playedMs
            acc.titles += l.title
        }
    }
    return artists.entries.sortedByDescending { it.value.ms }.map { GenreTask(it.key, it.value.name, it.value.titles.toList()) }
}

/**
 * Жанры артистов: медленная фоновая очередь запросов к Apple. Пока согласие не [GenreConsent.YES], не уходит ни одного
 * запроса; выключение отменяет и очередь, и идущий запрос.
 */
class GenreService(
    private val listens: suspend () -> List<ListenRecord>,
    private val listenCount: Flow<Int>,
    private val settings: SettingsRepository,
    private val network: NetworkMonitor,
    private val source: GenreSource,
    private val cache: GenreCache,
    private val scope: CoroutineScope,
    private val startDelayMs: Long = 30_000L,
    private val gapMs: Long = ItunesGenres.GAP_MS,
) {
    private var job: Job? = null

    /** Для отчёта: ключ артиста → жанр (null — спрашивали, не нашлось). null целиком — жанры выключены. */
    val lookup: Flow<Map<String, String?>?> =
        combine(settings.settings.map { it.genreConsent == GenreConsent.YES }.distinctUntilChanged(), cache.entries) { on, e ->
            if (on) e.mapValues { it.value.genre } else null
        }.distinctUntilChanged()

    @Synchronized
    fun start() {
        if (job != null) return
        job = scope.launch {
            delay(startDelayMs)
            settings.settings.map { it.genreConsent == GenreConsent.YES }.distinctUntilChanged()
                .collectLatest { on -> if (on) work() }
        }
    }

    /**
     * Статистику сбросили: идущая очередь собрана по удалённым прослушиваниям. Сначала дожидаемся её остановки (чтобы
     * ни один ответ не попал в кэш после очистки), потом очищаем и начинаем заново по тому, что осталось.
     */
    suspend fun forget() {
        val old = synchronized(this) { job.also { job = null } }
        old?.cancelAndJoin()
        cache.clear()
        if (old != null) start()
    }

    /** Есть связь, а на мобильной сети не включена экономия трафика. */
    private suspend fun awaitNetwork() {
        combine(network.isOnline, network.isWifi, settings.settings) { online, wifi, s -> online && (wifi || !s.dataSaverMobile) }.first { it }
    }

    private suspend fun work() {
        var limitedPause = LIMITED_PAUSE_MS
        while (true) {
            val queue = genreQueue(listens(), cache.fresh())
            if (queue.isEmpty()) {
                // ждём новых прослушиваний
                withTimeoutOrNull(IDLE_MS) { listenCount.drop(1).first() }
                delay(gapMs)
                continue
            }
            for (task in queue) {
                var failures = 0
                while (true) {
                    awaitNetwork()
                    val answer = source.find(task.name, task.titles)
                    if (answer is GenreAnswer.Retry) {
                        if (answer.limited) {
                            delay(limitedPause)
                            limitedPause = (limitedPause * 2).coerceAtMost(MAX_PAUSE_MS)
                        } else {
                            delay(ERROR_PAUSE_MS)
                            // один «ломаный» артист не держит всю очередь: вернёмся к нему на следующем круге
                            if (++failures >= 3) break
                        }
                        continue
                    }
                    limitedPause = LIMITED_PAUSE_MS
                    cache.put(task.key, (answer as? GenreAnswer.Found)?.genre)
                    delay(gapMs)
                    break
                }
            }
        }
    }

    companion object {
        const val LIMITED_PAUSE_MS = 10 * 60_000L
        const val ERROR_PAUSE_MS = 2 * 60_000L
        const val MAX_PAUSE_MS = 60 * 60_000L
        const val IDLE_MS = 30 * 60_000L
    }
}
