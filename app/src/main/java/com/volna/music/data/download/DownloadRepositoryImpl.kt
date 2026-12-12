package com.volna.music.data.download

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.volna.music.di.AppScope
import com.volna.music.domain.DownloadItem
import com.volna.music.domain.DownloadRepository
import com.volna.music.domain.DownloadStatus
import com.volna.music.domain.NetworkMonitor
import com.volna.music.domain.PlaybackEvent
import com.volna.music.domain.PlaybackEventBus
import com.volna.music.domain.SettingsRepository
import com.volna.music.domain.model.AlbumRef
import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.AudioQuality
import com.volna.music.domain.model.Track
import com.volna.music.player.ArtistDto
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Скачивание: очередь в WorkManager (по воркеру на трек), метаданные и статусы в Room.
 * Обложки сохраняются локально, `Track.thumbnailUrl` скачанных треков указывает на локальный файл.
 *
 * Класс создаётся лениво при первом внедрении; подписка на «Нравится» (autoDownloadLiked) работает
 * с этого момента — достаточно того, что его создаёт PlayerController.
 */
@Singleton
class DownloadRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    db: DownloadsDatabase,
    private val storage: DownloadStorage,
    private val settings: SettingsRepository,
    private val network: NetworkMonitor,
    bus: PlaybackEventBus,
    @AppScope private val scope: CoroutineScope,
    private val json: Json,
) : DownloadRepository {

    private val dao = db.dao()
    private val work by lazy { WorkManager.getInstance(context) }
    private val artistsSerializer = ListSerializer(ArtistDto.serializer())

    override val downloads: StateFlow<List<DownloadItem>> = combine(
        dao.observeAll(),
        settings.settings.map { it.downloadWifiOnly }.distinctUntilChanged(),
        network.isOnline,
        network.isWifi,
    ) { rows, wifiOnly, online, wifi ->
        val blocked = !online || (wifiOnly && !wifi)
        rows.map { toItem(it, blocked) }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    init {
        scope.launch(Dispatchers.IO) { reconcile() }
        // Автоскачивание лайкнутых.
        scope.launch {
            bus.events.filterIsInstance<PlaybackEvent.Liked>().collect { e ->
                com.volna.music.player.safelySuspend(TAG) {
                    val s = settings.settings.value
                    if (s.autoDownloadLiked) download(listOf(e.track), s.downloadQuality ?: AudioQuality.HIGH)
                }
            }
        }
        // «Только Wi-Fi» поменялось: у поставленных в очередь работ пересоздаём ограничения.
        scope.launch {
            settings.settings.map { it.downloadWifiOnly }.distinctUntilChanged().drop(1).collect {
                com.volna.music.player.safelySuspend(TAG) {
                    withContext(Dispatchers.IO) {
                        dao.all().filter { it.status == "QUEUED" || it.status == "DOWNLOADING" }.forEach { enqueue(it.videoId, replace = true) }
                    }
                }
            }
        }
    }

    override fun status(videoId: String): Flow<DownloadStatus?> =
        downloads.map { list -> list.firstOrNull { it.track.videoId == videoId }?.status }.distinctUntilChanged()

    override suspend fun download(tracks: List<Track>, quality: AudioQuality?) {
        val q = quality ?: settings.settings.value.downloadQuality ?: AudioQuality.HIGH
        val now = System.currentTimeMillis()
        withContext(Dispatchers.IO) {
            for (t in tracks.distinctBy { it.videoId }) {
                val existing = dao.get(t.videoId)
                when {
                    existing != null && existing.status == "DONE" && existing.fileName?.let { storage.audioFile(it).exists() } == true -> continue
                    existing != null && (existing.status == "QUEUED" || existing.status == "DOWNLOADING") -> {
                        enqueue(t.videoId, replace = false)
                        continue
                    }
                }
                // Частичный файл другого качества может иметь другой itag — воркер сам решит, годится ли он для докачки.
                dao.upsert(
                    DownloadEntity(
                        videoId = t.videoId, title = t.title,
                        artistsJson = json.encodeToString(artistsSerializer, t.artists.map { ArtistDto(it.id, it.name) }),
                        albumId = t.album?.id, albumTitle = t.album?.title, durationMs = t.durationMs,
                        thumbnailUrl = t.thumbnailUrl, isExplicit = t.isExplicit, isVideo = t.isVideo,
                        quality = q.name, status = "QUEUED",
                        bytes = existing?.takeIf { it.quality == q.name }?.bytes ?: 0,
                        totalBytes = existing?.takeIf { it.quality == q.name }?.totalBytes ?: 0,
                        itag = existing?.takeIf { it.quality == q.name }?.itag ?: 0,
                        addedAt = existing?.addedAt ?: now, updatedAt = now,
                    ),
                )
                enqueue(t.videoId, replace = existing != null)
            }
        }
    }

    override suspend fun remove(videoIds: List<String>) = withContext(Dispatchers.IO) {
        videoIds.forEach { work.cancelUniqueWork(workName(it)) }
        videoIds.forEach { storage.deleteAll(it) }
        dao.delete(videoIds)
    }

    override suspend fun usedBytes(): Long = withContext(Dispatchers.IO) { dao.sumBytes() }

    override suspend fun localFile(videoId: String): File? = withContext(Dispatchers.IO) {
        val e = dao.get(videoId) ?: return@withContext null
        if (e.status != "DONE") return@withContext null
        val f = e.fileName?.let(storage::audioFile)
        if (f != null && f.length() > 0) f else {
            // Файл пропал (очистили данные, вручную): запись больше не соответствует действительности.
            dao.delete(listOf(videoId))
            null
        }
    }

    override suspend fun downloadedTracks(): List<Track> = withContext(Dispatchers.IO) {
        dao.all().filter { it.status == "DONE" && it.fileName?.let { n -> storage.audioFile(n).exists() } == true }
            .sortedByDescending { it.addedAt }
            .map(::toTrack)
    }

    /** Повторить неудавшиеся загрузки (кнопка «Повторить» в UI). */
    suspend fun retryFailed() = withContext(Dispatchers.IO) {
        dao.all().filter { it.status == "FAILED" }.forEach {
            dao.setStatus(it.videoId, "QUEUED", null, System.currentTimeMillis())
            enqueue(it.videoId, replace = true)
        }
    }

    // ───── внутреннее ─────

    private fun enqueue(videoId: String, replace: Boolean) {
        val wifiOnly = settings.settings.value.downloadWifiOnly
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf(DownloadWorker.KEY_VIDEO_ID to videoId))
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                    .build(),
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag(WORK_TAG)
            .build()
        work.enqueueUniqueWork(workName(videoId), if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, request)
    }

    /** Запуск приложения: незавершённые записи возвращаются в очередь, записи без файлов удаляются. */
    private suspend fun reconcile() {
        runCatching {
            for (e in dao.all()) {
                when (e.status) {
                    "DONE" -> if (e.fileName?.let { storage.audioFile(it).exists() } != true) dao.delete(listOf(e.videoId))
                    "DOWNLOADING", "QUEUED" -> {
                        if (e.status == "DOWNLOADING") dao.setStatus(e.videoId, "QUEUED", null, System.currentTimeMillis())
                        val infos = work.getWorkInfosForUniqueWork(workName(e.videoId)).get()
                        if (infos.none { !it.state.isFinished }) enqueue(e.videoId, replace = true)
                    }
                }
            }
        }
    }

    private fun toItem(e: DownloadEntity, blocked: Boolean): DownloadItem {
        val status = when (e.status) {
            "DONE" -> DownloadStatus.DONE
            "FAILED" -> DownloadStatus.FAILED
            "DOWNLOADING" -> if (blocked) DownloadStatus.PAUSED else DownloadStatus.DOWNLOADING
            else -> if (blocked) DownloadStatus.PAUSED else DownloadStatus.QUEUED
        }
        val progress = when {
            status == DownloadStatus.DONE -> 1f
            e.totalBytes > 0 -> (e.bytes.toFloat() / e.totalBytes).coerceIn(0f, 1f)
            else -> 0f
        }
        return DownloadItem(
            track = toTrack(e), status = status, progress = progress, bytes = e.bytes,
            quality = runCatching { AudioQuality.valueOf(e.quality) }.getOrDefault(AudioQuality.HIGH), error = e.error,
        )
    }

    private fun toTrack(e: DownloadEntity): Track {
        val artists = runCatching { json.decodeFromString(artistsSerializer, e.artistsJson) }.getOrDefault(emptyList())
        val localCover = e.coverFileName?.let(storage::coverFile)?.takeIf { it.exists() }
        return Track(
            videoId = e.videoId, title = e.title,
            artists = artists.map { ArtistRef(it.id, it.name) },
            album = e.albumId?.let { AlbumRef(it, e.albumTitle ?: "") },
            durationMs = e.durationMs,
            thumbnailUrl = localCover?.toURI()?.toString() ?: e.thumbnailUrl,
            isExplicit = e.isExplicit, isVideo = e.isVideo,
        )
    }

    companion object {
        const val WORK_TAG = "volna_download"
        private const val TAG = "DownloadRepo"
        fun workName(videoId: String) = "download:$videoId"
    }
}
