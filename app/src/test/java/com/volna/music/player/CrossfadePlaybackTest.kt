package com.volna.music.player

import android.content.Context
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.Clock
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.test.utils.FakeClock
import androidx.media3.test.utils.robolectric.RobolectricUtil
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/**
 * Кроссфейд на настоящих ExoPlayer (media3-test-utils, FakeClock): основной плеер + «призрак» + [CrossfadeCoordinator].
 * Дорожки — PCM WAV, сгенерированные тут же.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CrossfadePlaybackTest {
    @get:Rule val codecs = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    private data class Sample(
        val t: Long, val phaseActive: Boolean, val mainIdx: Int, val mainVol: Float, val mainPlaying: Boolean, val mainPos: Long,
        val ghostVol: Float, val ghostPlaying: Boolean, val ghostPos: Long,
    )

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val clock = FakeClock(/* isAutoAdvancing = */ true)
    private val samples = ArrayList<Sample>()
    private lateinit var main: ExoPlayer
    private lateinit var ghostPlayer: ExoPlayer
    private lateinit var coordinator: CrossfadeCoordinator
    private lateinit var a: File
    private lateinit var b: File
    private var seconds = 6
    private val tails = ArrayList<Long>()
    private val ghostErrors = java.util.concurrent.atomic.AtomicInteger()

    @Before fun setUp() {
        org.robolectric.shadows.ShadowLog.stream = System.out
        a = wav("a.wav", 20)
        b = wav("b.wav", 20)
    }

    @After fun tearDown() {
        if (::coordinator.isInitialized) coordinator.release()
        if (::main.isInitialized) main.release()
    }

    private fun wav(name: String, sec: Int): File {
        val rate = 8000
        val n = rate * sec
        val bb = ByteBuffer.allocate(44 + n * 2).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray()).putInt(36 + n * 2).put("WAVE".toByteArray()).put("fmt ".toByteArray())
        bb.putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        bb.put("data".toByteArray()).putInt(n * 2)
        for (i in 0 until n) bb.putShort((sin(2 * PI * 440 * i / rate) * 8000).toInt().toShort())
        return File(context.cacheDir, name).also { it.writeBytes(bb.array()) }
    }

    private fun item(f: File, id: String) = MediaItem.Builder().setMediaId(id).setUri(f.toURI().toString().replace("file:/", "file:///")).build()

    /** Источник, который не открывается: призрак «не прогревается». */
    private class BrokenFactory : DataSource.Factory {
        override fun createDataSource(): DataSource = object : DataSource {
            override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {}
            override fun open(dataSpec: DataSpec): Long = throw IOException("нет данных (тест)")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = throw IOException("нет данных (тест)")
            override fun getUri(): android.net.Uri? = null
            override fun close() {}
        }
    }

    private fun build(ghostBroken: Boolean = false, nextReady: Boolean = true, tolerance: Long = CrossfadeCoordinator.LATE_START_TOLERANCE_MS) {
        main = TestExoPlayerBuilder(context).setClock(clock).build()
        ghostPlayer = TestExoPlayerBuilder(context).setClock(clock).apply {
            if (ghostBroken) setMediaSourceFactory(DefaultMediaSourceFactory(BrokenFactory()))
        }.build()
        val ghost = GhostVoice { ghostPlayer }
        val looper = Looper.getMainLooper()
        coordinator = CrossfadeCoordinator(
            main = main, ghost = ghost, clock = clock, looper = looper,
            seconds = { seconds },
            nextTrack = { NextTrackInfo(ready = nextReady, blocked = false, durationMs = 20_000) },
            advanceMain = { main.seekToNextMediaItem() },
            lateStartToleranceMs = tolerance,
            onGhostTail = { tails += it },
        )
        ghostPlayer.addListener(object : Player.Listener {
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) { ghostErrors.incrementAndGet() }
        })
        main.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { if (isPlaying) coordinator.onIncomingPlaying() }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = coordinator.onForeignTransition()
            override fun onPositionDiscontinuity(o: Player.PositionInfo, n: Player.PositionInfo, reason: Int) {
                println("DISCONTINUITY reason=$reason ${o.mediaItemIndex}@${o.positionMs} -> ${n.mediaItemIndex}@${n.positionMs} starting=${coordinator.isStarting} t=${clock.elapsedRealtime()}")
                coordinator.onDiscontinuity(reason)
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = coordinator.onPlayWhenReadyChanged(playWhenReady)
        })
        main.setMediaItems(listOf(item(a, "a"), item(b, "b")))
        val handler = clock.createHandler(looper, null)
        // тикер контроллера (250 мс) и сэмплер (10 мс)
        handler.post(object : Runnable {
            override fun run() { if (main.isPlaying) coordinator.maybeStart(); handler.postDelayed(this, 250) }
        })
        handler.post(object : Runnable {
            override fun run() {
                samples += Sample(
                    clock.elapsedRealtime(), coordinator.isActive, main.currentMediaItemIndex, main.volume, main.isPlaying, main.currentPosition,
                    ghostPlayer.volume, ghostPlayer.isPlaying, ghost.positionMs,
                )
                handler.postDelayed(this, 10)
            }
        })
        main.prepare()
        main.play()
    }

    private fun runUntil(timeoutMs: Long = 120_000, cond: () -> Boolean) =
        RobolectricUtil.runMainLooperUntil({ cond() }, timeoutMs, clock)

    @Test fun `during the fade both players sound, volumes ramp, tail is not cut`() {
        build()
        runUntil { main.currentMediaItemIndex == 1 }
        runUntil { !coordinator.isActive }
        println("SAMPLES\n" + samples.filterIndexed { i, _ -> i % 5 == 0 }.joinToString("\n") { it.toString() })
        val fading = samples.filter { it.phaseActive && it.mainVol > 0.001f && it.ghostPlaying && it.mainPlaying }
        assertTrue("переход должен звучать обоими плеерами, сэмплов: ${fading.size}", fading.size >= 20)
        // громкости: уходящий падает, входящий растёт
        assertTrue(fading.zipWithNext().all { (p, q) -> q.ghostVol <= p.ghostVol + 1e-4f && q.mainVol >= p.mainVol - 1e-4f })
        assertTrue("уходящий начинает с ~1: ${fading.first().ghostVol}", fading.first().ghostVol > 0.9f)
        assertTrue("входящий начинает с ~0: ${fading.first().mainVol}", fading.first().mainVol < 0.2f)
        assertTrue(fading.last().ghostVol < 0.2f && fading.last().mainVol > 0.9f)
        // хвост не обрезан: призрак доиграл почти до конца трека A (20 с)
        assertTrue("позиция призрака в конце: ${fading.maxOf { it.ghostPos }}", fading.maxOf { it.ghostPos } >= 19_000)
        // и длительность перехода ≈ 6 с
        val ms = fading.last().t - fading.first().t
        assertTrue("длительность перехода $ms", ms in 5_000..7_000)
        assertEquals(1f, main.volume, 1e-4f)
        assertFalse(ghostPlayer.isPlaying)
    }

    @Test fun `unready ghost - no early transition, plain gapless at the end of track`() {
        build(ghostBroken = true)
        runUntil { main.currentMediaItemIndex == 1 }
        val lastOnA = samples.last { it.mainIdx == 0 }
        assertTrue("переход не должен начаться раньше конца: pos=${lastOnA.mainPos}", lastOnA.mainPos >= 19_000)
        assertTrue(samples.none { it.phaseActive })
        assertTrue(samples.all { !it.ghostPlaying })
        assertTrue("громкость основного всегда 1", samples.all { it.mainVol == 1f })
    }

    @Test fun `next track not ready - no crossfade`() {
        build(nextReady = false)
        runUntil { main.currentMediaItemIndex == 1 }
        assertTrue(samples.none { it.phaseActive })
        assertTrue(samples.last { it.mainIdx == 0 }.mainPos >= 19_000)
    }

    @Test fun `manual seek during the fade cancels it - ghost silent, incoming at full volume`() {
        build()
        runUntil { coordinator.isActive && main.volume > 0.05f }
        main.seekTo(5_000)
        runUntil { !coordinator.isActive }
        assertEquals(1f, main.volume, 1e-4f)
        assertFalse(ghostPlayer.isPlaying)
    }

    @Test fun `pause during the fade pauses the ghost too and resume continues`() {
        build()
        runUntil { coordinator.isActive && main.volume > 0.1f }
        main.pause()
        runUntil { !ghostPlayer.isPlaying }
        val volAtPause = main.volume
        assertTrue(coordinator.isActive)
        main.play()
        runUntil { !coordinator.isActive }
        assertTrue(volAtPause < 1f)
        assertEquals(1f, main.volume, 1e-4f)
    }

    @Test fun `failed ghost warm-up is not retried every tick for the rest of the track`() {
        build(ghostBroken = true)
        runUntil { main.currentMediaItemIndex == 1 }
        assertTrue("призрак падал ${ghostErrors.get()} раз, ожидалось не больше 2", ghostErrors.get() in 1..2)
    }

    @Test fun `no fade ticks are scheduled while paused`() {
        build()
        runUntil { coordinator.isActive && main.volume > 0.1f }
        main.pause()
        runUntil { !ghostPlayer.isPlaying }
        val before = coordinator.tickCount
        val until = clock.elapsedRealtime() + 5_000
        runUntil { clock.elapsedRealtime() >= until }
        assertTrue("тиков на паузе: ${coordinator.tickCount - before}", coordinator.tickCount - before <= 1)
        main.play()
        runUntil { !coordinator.isActive }
        assertEquals(1f, main.volume, 1e-4f)
    }

    @Test fun `tail credited to stats is what the ghost really played`() {
        build()
        runUntil { main.currentMediaItemIndex == 1 }
        runUntil { !coordinator.isActive }
        assertEquals(tails.toString(), 1, tails.size)
        assertTrue("хвост ${tails[0]}", tails[0] in 4_500..6_500)
    }

    @Test fun `cancelled fade credits only the short played tail`() {
        build()
        runUntil { coordinator.isActive && main.volume > 0.05f }
        main.seekTo(5_000)
        runUntil { !coordinator.isActive }
        assertTrue("хвост отменённого перехода ${tails}", tails.all { it < 3_000 })
    }

    @Test fun `no silence before the fade - ghost sounds before main leaves the outgoing track`() {
        build()
        runUntil { main.currentMediaItemIndex == 1 }
        runUntil { !coordinator.isActive }
        val from = samples.indexOfFirst { it.ghostPlaying }
        val to = samples.indexOfLast { it.phaseActive }
        assertTrue("переход не найден", from >= 0 && to > from)
        val window = samples.subList(from, to + 1)
        val silent = window.filter { !((it.mainPlaying && it.mainVol > 0f) || (it.ghostPlaying && it.ghostVol > 0f)) }
        assertTrue("интервалы тишины: ${silent.map { it.t }}", silent.isEmpty())
        // уходящий трек: пока основной ещё на A, он звучит с громкостью 1; в момент ухода основного призрак уже играет
        val firstOnB = window.first { it.mainIdx == 1 }
        assertTrue("призрак играет к моменту ухода основного: $firstOnB", firstOnB.ghostPlaying && firstOnB.ghostVol > 0.9f)
        // хвост продолжается с той позиции, где был уходящий трек (точность ~150 мс)
        val firstGhost = window.first { it.ghostPlaying }
        val lastMainA = window.last { it.mainIdx == 0 }
        assertTrue("призрак стартовал с ${firstGhost.ghostPos}, основной на ${firstGhost.mainPos}", firstGhost.mainIdx == 0 && kotlin.math.abs(firstGhost.ghostPos - firstGhost.mainPos) <= 150)
        assertTrue("при уходе основного A=${lastMainA.mainPos}, призрак=${firstOnB.ghostPos}", kotlin.math.abs(firstOnB.ghostPos - lastMainA.mainPos) <= 200)
    }
}
