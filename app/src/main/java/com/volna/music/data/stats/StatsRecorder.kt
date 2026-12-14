package com.volna.music.data.stats

import android.util.Log
import com.volna.music.di.AppScope
import com.volna.music.domain.DownloadRepository
import com.volna.music.domain.DownloadStatus
import com.volna.music.domain.PlaybackEvent
import com.volna.music.domain.PlaybackEventBus
import com.volna.music.domain.QueueSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

internal val StatsJson = Json { ignoreUnknownKeys = true; explicitNulls = false }
private val artistsSerializer = ListSerializer(StatsArtist.serializer())

internal fun encodeArtists(list: List<StatsArtist>): String = StatsJson.encodeToString(artistsSerializer, list)
internal fun decodeArtists(json: String): List<StatsArtist> =
    try { StatsJson.decodeFromString(artistsSerializer, json) } catch (e: Exception) { emptyList() }

/**
 * Пишет статистику в локальную базу [StatsDatabase]: прослушивания (из [com.volna.music.player.PlaybackTracker]),
 * события «из волны» (лайк, плейлист, скачивание, новый исполнитель). Не зависит от сети, аккаунта и YouTube.
 * Запись идёт строго по порядку через одну очередь; ошибки БД не должны ронять плеер.
 */
@Singleton
class StatsRecorder @Inject constructor(
    private val dao: StatsDao,
    private val tags: TrackTagsProvider,
    private val bus: PlaybackEventBus,
    private val downloads: DownloadRepository,
    @AppScope private val scope: CoroutineScope,
) : ListenSink {
    private val queue = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    /** Трек, который сейчас играет из волны (лайк/скачивание текущего трека — «из волны», даже если запись ещё не готова). */
    private var currentWaveId: String? = null
    private val downloadStatus = HashMap<String, DownloadStatus>()

    init {
        scope.launch {
            for (job in queue) {
                try { job() } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w(TAG, "запись статистики: ${e.message}") }
            }
        }
        scope.launch { bus.events.collect { e -> enqueue { onBusEvent(e) } } }
        scope.launch { downloads.downloads.collect { list -> enqueue { onDownloads(list) } } }
    }

    private fun enqueue(job: suspend () -> Unit) { queue.trySend(job) }

    /** Дождаться, пока обработаны все поставленные в очередь записи (тесты, экспорт, сброс). */
    suspend fun flush() {
        val done = CompletableDeferred<Unit>()
        queue.trySend { done.complete(Unit) }
        done.await()
    }

    override fun checkpoint(s: ListenSnapshot) { enqueue { write(s, finished = false, outcome = ListenOutcome.INTERRUPTED) } }

    override fun finish(s: ListenSnapshot, outcome: ListenOutcome) { enqueue { write(s, finished = true, outcome = outcome) } }

    internal suspend fun write(s: ListenSnapshot, finished: Boolean, outcome: ListenOutcome) {
        if (s.playedMs < ListenThreshold.DISCARD_BELOW_MS) return
        val t = s.track
        val duration = s.durationMs.takeIf { it > 0 } ?: t.durationMs ?: 0L
        val counted = ListenThreshold.counted(s.playedMs, duration)
        val artists = t.artists.map { StatsArtist(it.id, it.name) }
        val source = StatsSource.of(s.source)
        dao.upsertListen(
            ListenEntity(
                id = s.id, videoId = t.videoId, title = t.title, artistsJson = encodeArtists(artists),
                albumId = t.album?.id, albumTitle = t.album?.title, durationMs = duration, thumbnailUrl = t.thumbnailUrl,
                startedAt = s.startedAt, playedMs = s.playedMs, source = source.name, offline = s.offline,
                outcome = outcome.name, counted = counted, tags = tags.tagsFor(t.videoId).joinToString(" "),
                finished = finished,
            ),
        )
        if (finished && counted) {
            for (a in artists) {
                val fresh = dao.markArtistSeen(ArtistSeenEntity(a.key, a.name, s.startedAt, source == StatsSource.WAVE)) >= 0
                if (fresh && source == StatsSource.WAVE) {
                    dao.insertWaveEvent(WaveEventEntity(at = s.startedAt, type = WaveEventType.NEW_ARTIST.name, videoId = t.videoId, artistKey = a.key))
                }
            }
        }
    }

    internal suspend fun onBusEvent(e: PlaybackEvent) {
        when (e) {
            is PlaybackEvent.Started -> currentWaveId = if (e.source is QueueSource.Wave) e.track.videoId else null
            is PlaybackEvent.Liked -> waveEvent(WaveEventType.LIKE, e.track.videoId, e.source, e.timestampMs)
            is PlaybackEvent.AddedToPlaylist -> waveEvent(WaveEventType.ADD_TO_PLAYLIST, e.track.videoId, e.source, e.timestampMs)
            else -> Unit
        }
    }

    /** Скачивание: считаем переход «качается → готово» (то, что уже было скачано при запуске, не считается). */
    internal suspend fun onDownloads(list: List<com.volna.music.domain.DownloadItem>) {
        for (item in list) {
            val id = item.track.videoId
            val prev = downloadStatus.put(id, item.status)
            if (prev != null && prev != DownloadStatus.DONE && item.status == DownloadStatus.DONE) {
                waveEvent(WaveEventType.DOWNLOAD, id, null, System.currentTimeMillis())
            }
        }
        downloadStatus.keys.retainAll(list.mapTo(HashSet()) { it.track.videoId })
    }

    private suspend fun waveEvent(type: WaveEventType, videoId: String, source: QueueSource?, at: Long) {
        val fromWave = source is QueueSource.Wave || videoId == currentWaveId || dao.waveListens(videoId) > 0
        if (fromWave) dao.insertWaveEvent(WaveEventEntity(at = at, type = type.name, videoId = videoId, artistKey = null))
    }

    suspend fun reset() {
        flush()
        dao.clearListens(); dao.clearWaveEvents(); dao.clearArtistsSeen()
        downloadStatus.clear()
    }

    private companion object { const val TAG = "StatsRecorder" }
}
