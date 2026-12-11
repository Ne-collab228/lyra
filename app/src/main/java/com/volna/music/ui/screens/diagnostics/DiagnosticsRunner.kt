package com.volna.music.ui.screens.diagnostics

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.volna.music.data.stream.StreamResolverExtras
import com.volna.music.domain.StreamInfo
import com.volna.music.domain.StreamResolver
import com.volna.music.domain.StreamUnavailableException
import com.volna.music.domain.model.AudioQuality
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** Проверка одного трека: diagnose → resolve → загрузка 2 чанков → 5 секунд ExoPlayer. */
class DiagnosticsRunner(
    private val context: Context,
    private val resolver: StreamResolver,
    private val extras: StreamResolverExtras? = null,
    private val http: OkHttpClient,
) {
    suspend fun run(track: DiagTrack, playback: Boolean, onStep: (String) -> Unit): TrackReport {
        onStep("${track.title}: клиенты…")
        val attempts = try {
            resolver.diagnose(track.videoId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        onStep("${track.title}: цепочка…")
        val tResolve = System.currentTimeMillis()
        val info: StreamInfo? = try {
            resolver.resolve(track.videoId, AudioQuality.HIGH, forDownload = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: StreamUnavailableException) {
            return TrackReport(track, attempts, resolveError = "все клиенты отказали")
        } catch (e: Exception) {
            return TrackReport(track, attempts, resolveError = e.javaClass.simpleName + ": " + e.message)
        }
        info!!
        val resolveMs = System.currentTimeMillis() - tResolve
        val alt = extras?.alternativeOf(track.videoId)
        onStep("${track.title}: загрузка чанков…")
        val chunks = downloadChunks(info)
        var pb: PlaybackResult? = null
        if (playback && chunks.ok) {
            onStep("${track.title}: воспроизведение 5 с…")
            pb = playFiveSeconds(info)
        }
        return TrackReport(track, attempts, info.client, info.itag, null, alt, resolveMs, chunks, pb)
    }

    /** Два последовательных Range-чанка по 512 КБ — как будет качать загрузчик. */
    suspend fun downloadChunks(info: StreamInfo, chunk: Long = 512 * 1024): ChunkResult = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        var total = 0L
        try {
            for (i in 0 until 2) {
                val start = i * chunk
                val rb = Request.Builder().url(info.url).header("Range", "bytes=$start-${start + chunk - 1}")
                for ((k, v) in info.requestHeaders) rb.header(k, v)
                http.newCall(rb.build()).execute().use { r ->
                    if (r.code != 200 && r.code != 206) return@withContext ChunkResult(false, "чанк ${i + 1}: HTTP ${r.code}", total, System.currentTimeMillis() - t0)
                    total += r.body.bytes().size
                }
            }
            ChunkResult(true, "$total Б за ${System.currentTimeMillis() - t0} мс", total, System.currentTimeMillis() - t0)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ChunkResult(false, e.javaClass.simpleName + ": " + e.message, total, System.currentTimeMillis() - t0)
        }
    }

    /** Реальное воспроизведение через ExoPlayer (тихо, громкость 30%); успех — позиция ≥ 5 с. */
    suspend fun playFiveSeconds(info: StreamInfo): PlaybackResult = withContext(Dispatchers.Main) {
        val dsf = OkHttpDataSource.Factory(http).setDefaultRequestProperties(info.requestHeaders)
        val player = ExoPlayer.Builder(context).build()
        var error: PlaybackException? = null
        player.addListener(object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) { error = e }
        })
        try {
            player.volume = 0.3f
            player.setMediaSource(ProgressiveMediaSource.Factory(dsf).createMediaSource(MediaItem.fromUri(info.url)))
            player.prepare()
            player.playWhenReady = true
            val t0 = System.currentTimeMillis()
            var firstSound: Long? = null
            while (System.currentTimeMillis() - t0 < 25_000) {
                error?.let { return@withContext PlaybackResult(false, "${it.errorCodeName}: ${it.cause?.message ?: it.message}", firstSound) }
                if (firstSound == null && player.isPlaying && player.currentPosition > 0) firstSound = System.currentTimeMillis() - t0
                if (player.currentPosition >= 5_000) return@withContext PlaybackResult(true, "дошло до ${player.currentPosition} мс", firstSound)
                delay(50)
            }
            PlaybackResult(false, "таймаут: позиция ${player.currentPosition} мс, состояние ${player.playbackState}")
        } finally {
            player.release()
        }
    }
}
