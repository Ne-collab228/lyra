package com.volna.music.data.download

import kotlinx.coroutines.flow.first
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.volna.music.domain.NetworkMonitor
import com.volna.music.domain.SettingsRepository
import com.volna.music.domain.StreamResolver
import com.volna.music.domain.model.AudioQuality
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Зависимости воркера берём из Hilt-графа через EntryPoint, чтобы не подменять WorkerFactory/Application. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface DownloadEntryPoint {
    fun dao(): DownloadDao
    fun resolver(): StreamResolver
    fun okHttp(): OkHttpClient
    fun settings(): SettingsRepository
    fun network(): NetworkMonitor
    fun storage(): DownloadStorage
}

/** Один воркер = один трек. Параллельно качаются не больше [MAX_PARALLEL] треков; на один videoId — один воркер. */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val id = inputData.getString(KEY_VIDEO_ID) ?: return Result.failure()
        val ep = EntryPointAccessors.fromApplication(applicationContext, DownloadEntryPoint::class.java)
        val lock = locks.getOrPut(id) { Mutex() }
        return lock.withLock { slots.withPermit { run(ep, id) } }
    }

    private suspend fun run(ep: DownloadEntryPoint, id: String): Result {
        val dao = ep.dao()
        val storage = ep.storage()
        // Загрузки, поставленные во время переноса файлов, ждут его окончания (иначе пишут в корень, который переключается).
        storage.movingFlow.first { !it }
        val entity = dao.get(id) ?: return Result.success()
        if (entity.status == "DONE" && entity.fileName?.let { storage.findAudio(it) } != null) return Result.success()

        ep.settings().loaded.first { it }
        val s = ep.settings().settings.value
        if (!ep.network().isOnline.value || (s.downloadWifiOnly && !ep.network().isWifi.value)) {
            dao.setStatus(id, "QUEUED", null, System.currentTimeMillis())
            return Result.retry()
        }

        var budget = 0L
        if (s.storageLimitMb > 0) {
            budget = s.storageLimitMb * 1024L * 1024L - (dao.sumBytes() - entity.bytes)
            if (budget <= 0) return fail(dao, id, StorageLimitException().message!!)
        }

        val quality = runCatching { AudioQuality.valueOf(entity.quality) }.getOrDefault(AudioQuality.HIGH)
        val part = storage.partFile(id)
        val bytes = AtomicLong(if (part.exists()) part.length() else 0L)
        val total = AtomicLong(entity.totalBytes)
        val itag = AtomicInteger(entity.itag)
        val title = entity.title

        setForegroundSafe(title, null, dao)
        dao.setStatus(id, "DOWNLOADING", null, System.currentTimeMillis())

        return try {
            coroutineScope {
                val poller = launch {
                    while (true) {
                        delay(PROGRESS_INTERVAL_MS)
                        dao.setProgress(id, bytes.get(), total.get(), itag.get(), System.currentTimeMillis())
                        val t = total.get()
                        setForegroundSafe(title, if (t > 0) (bytes.get() * 100 / t).toInt() else null, dao)
                    }
                }
                try {
                    val downloader = TrackDownloader(ep.okHttp())
                    val result = downloader.download(
                        resolve = { force ->
                            if (force) ep.resolver().invalidate(id)
                            ep.resolver().resolve(id, quality, forDownload = true)
                        },
                        partFile = part,
                        partialItag = entity.itag.takeIf { it > 0 && part.exists() },
                        finalFile = { info -> storage.audioFile(id, TrackDownloader.extensionFor(info.mimeType)) },
                        maxBytes = budget,
                        onStarted = { info -> itag.set(info.itag); info.contentLength?.let(total::set) },
                        onProgress = { b, t -> bytes.set(b); if (t > 0) total.set(t) },
                    )
                    poller.cancel()
                    val cover = downloadCover(ep.okHttp(), entity.thumbnailUrl, storage.coverTarget(id))
                    dao.markDone(
                        id, result.bytes, result.info.itag, result.info.mimeType, result.file.name,
                        cover?.name, result.info.loudnessDb, System.currentTimeMillis(),
                    )
                    Result.success()
                } finally {
                    poller.cancel()
                }
            }
        } catch (e: CancellationException) {
            // Остановка (смена сети/настроек, отмена): частичный файл остаётся для докачки.
            withContext(NonCancellable) { dao.setStatus(id, "QUEUED", null, System.currentTimeMillis()) }
            throw e
        } catch (e: PermanentDownloadException) {
            fail(dao, id, e.message ?: "Ошибка загрузки")
        } catch (e: Exception) {
            if (runAttemptCount + 1 >= MAX_WORK_ATTEMPTS) {
                fail(dao, id, e.message ?: "Ошибка загрузки")
            } else {
                dao.setStatus(id, "QUEUED", e.message, System.currentTimeMillis())
                Result.retry()
            }
        }
    }

    private suspend fun fail(dao: DownloadDao, id: String, message: String): Result {
        dao.setStatus(id, "FAILED", message, System.currentTimeMillis())
        return Result.failure()
    }

    private suspend fun downloadCover(client: OkHttpClient, url: String?, target: File): File? {
        if (url.isNullOrBlank() || !url.startsWith("http")) return null
        return withContext(Dispatchers.IO) {
            try {
                target.parentFile?.mkdirs()
                client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val tmp = File(target.path + ".tmp")
                    tmp.outputStream().use { out -> resp.body.byteStream().copyTo(out) }
                    if (tmp.length() == 0L) { tmp.delete(); null } else { target.delete(); tmp.renameTo(target); target }
                }
            } catch (e: IOException) {
                null
            }
        }
    }

    private suspend fun setForegroundSafe(title: String, progress: Int?, dao: DownloadDao) {
        // На Android 12+ foreground из фона может быть запрещён — тогда качаем без уведомления.
        runCatching {
            val waiting = dao.all().count { it.status == "QUEUED" || it.status == "DOWNLOADING" } - 1
            val n = DownloadNotifications.build(applicationContext, title, progress, waiting.coerceAtLeast(0))
            val nid = NOTIFICATION_BASE + (inputData.getString(KEY_VIDEO_ID).hashCode() and 0xFFFF)
            val info = if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(nid, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(nid, n)
            setForeground(info)
        }
    }

    companion object {
        const val KEY_VIDEO_ID = "videoId"
        const val MAX_PARALLEL = 2
        private const val MAX_WORK_ATTEMPTS = 6
        private const val PROGRESS_INTERVAL_MS = 700L
        private const val NOTIFICATION_BASE = 7_000
        private val slots = Semaphore(MAX_PARALLEL)
        private val locks = ConcurrentHashMap<String, Mutex>()
    }
}
