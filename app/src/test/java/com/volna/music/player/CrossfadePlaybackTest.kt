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
import java.util.concurrent.atomic.AtomicLong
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

    /** Источник с «сетевой» задержкой: каждое open() (первое и после перемотки) тормозит на [delayMs] реального времени. */
    private class SlowFactory(private val firstFree: Int, private val delayMs: (android.net.Uri) -> Long, private val opens: java.util.concurrent.atomic.AtomicInteger) : DataSource.Factory {
        override fun createDataSource(): DataSource {
            val inner = androidx.media3.datasource.DefaultDataSource.Factory(ApplicationProvider.getApplicationContext()).createDataSource()
            return object : DataSource by inner {
                override fun open(dataSpec: DataSpec): Long {
                    // первое открытие каждого источника (прогрев) быстрое; задержка — на повторные открытия (после seek) и на другие треки
                    val first = opens.incrementAndGet() <= firstFree
                    val d = if (first) 0L else delayMs(dataSpec.uri)
                    if (d > 0) Thread.sleep(d)
                    return inner.open(dataSpec)
                }
            }
        }
    }

    // FakeClock с автопродвижением бежит в тысячи раз быстрее реального времени, поэтому реальные задержки загрузки
    // здесь масштабированы: 20 мс реальных ≈ 300 мс «игрового» времени.
    private val opens = java.util.concurrent.atomic.AtomicInteger()
    /** Подмена позиции основного (скачки часов на устройстве); null — настоящая. */
    private var mainPosOverride: (() -> Long)? = null
    private val ghostDiscontinuities = ArrayList<Triple<Long, Int, Long>>() // время, причина, позиция после
    private var ghostSlowMs = 0L
    private var mainSlowMs = 0L

    private fun build(
        ghostBroken: Boolean = false, nextReady: Boolean = true, tolerance: Long = CrossfadeCoordinator.LATE_START_TOLERANCE_MS,
        slow: Boolean = false,
    ) {
        main = TestExoPlayerBuilder(context).setClock(clock).apply {
            if (slow) setMediaSourceFactory(DefaultMediaSourceFactory(SlowFactory(0, { u -> if (u.toString().endsWith("b.wav")) mainSlowMs else 0L }, java.util.concurrent.atomic.AtomicInteger())))
        }.build()
        ghostPlayer = TestExoPlayerBuilder(context).setClock(clock).apply {
            if (ghostBroken) setMediaSourceFactory(DefaultMediaSourceFactory(BrokenFactory()))
            else if (slow) setMediaSourceFactory(DefaultMediaSourceFactory(SlowFactory(1, { ghostSlowMs }, java.util.concurrent.atomic.AtomicInteger())))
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
            mainPosition = { mainPosOverride?.invoke() ?: main.currentPosition },
        )
        ghostPlayer.addListener(object : Player.Listener {
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) { ghostErrors.incrementAndGet() }
            override fun onPositionDiscontinuity(o: Player.PositionInfo, n: Player.PositionInfo, reason: Int) {
                ghostDiscontinuities += Triple(clock.elapsedRealtime(), reason, n.positionMs)
            }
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

    /** Оба молчат: основной не играет/громкость 0 и призрак не играет/громкость 0 — внутри перехода, после первого звука призрака. */
    private fun silentWindows(): List<Long> {
        val from = samples.indexOfFirst { it.ghostPlaying }
        val to = samples.indexOfLast { it.phaseActive }
        if (from < 0 || to <= from) return listOf(-1)
        return samples.subList(from, to + 1)
            .filter { !((it.mainPlaying && it.mainVol > 0f) || (it.ghostPlaying && it.ghostVol > 0f)) }.map { it.t }
    }

    private fun userSeeksOnGhost() = ghostDiscontinuities.filter { it.second == Player.DISCONTINUITY_REASON_SEEK }

    @Test fun `main position jumps +200ms in phase 1 - ghost is never re-sought, no double silence`() {
        // часы основного «прыгают» на +200 мс, как на Honor: раньше это приводило к перемотке призрака при commit
        val t0 = AtomicLong(-1)
        mainPosOverride = {
            val real = main.currentPosition
            if (ghostPlayer.isPlaying && t0.get() < 0) t0.set(clock.elapsedRealtime())
            if (t0.get() >= 0 && main.currentMediaItemIndex == 0) real + 200 else real
        }
        build()
        runUntil { main.currentMediaItemIndex == 1 }
        runUntil { !coordinator.isActive }
        assertTrue("перемоток призрака после старта: ${userSeeksOnGhost()}", userSeeksOnGhost().size <= 1) // максимум одна — подгонка при ПЕРВОМ старте
        val firstGhostPlay = samples.first { it.ghostPlaying }.t
        assertTrue("перемотка призрака после того, как он заиграл: ${userSeeksOnGhost()}", userSeeksOnGhost().none { it.first > firstGhostPlay })
        assertEquals("тишина в интервалах ${silentWindows()}", emptyList<Long>(), silentWindows())
        assertEquals(1f, main.volume, 1e-4f)
    }

    @Test fun `ghost READY delayed 300ms after seek - still no silence and no repeated seeks`() {
        ghostSlowMs = 20
        build(slow = true)
        runUntil { main.currentMediaItemIndex == 1 }
        runUntil { !coordinator.isActive }
        assertEquals("тишина в интервалах ${silentWindows()}", emptyList<Long>(), silentWindows())
        val firstGhostPlay = samples.first { it.ghostPlaying }.t
        assertTrue("перемотки призрака после заигрывания: ${userSeeksOnGhost()}", userSeeksOnGhost().none { it.first > firstGhostPlay })
    }

    @Test fun `cold cache with 1s latency per request - no dropout, ghost not re-sought`() {
        ghostSlowMs = 60
        mainSlowMs = 60
        build(slow = true)
        runUntil { main.currentMediaItemIndex == 1 }
        runUntil { !coordinator.isActive }
        val firstGhostPlay = samples.firstOrNull { it.ghostPlaying }
        assertTrue("призрак должен был заиграть", firstGhostPlay != null)
        assertTrue("перемотки призрака после заигрывания: ${userSeeksOnGhost()}", userSeeksOnGhost().none { it.first > firstGhostPlay!!.t })
        // до ухода основного на следующий трек (громкость 0) призрак уже звучит с громкостью 1
        val firstOnB = samples.firstOrNull { it.mainIdx == 1 }
        if (firstOnB != null) assertTrue("к уходу основного призрак звучит: $firstOnB", firstOnB.ghostPlaying && firstOnB.ghostVol > 0.9f)
    }

    @Test fun `mismatch over 300ms at handover - no ghost seek, crossfade cancelled, plain gapless`() {
        mainPosOverride = { main.currentPosition + (if (ghostPlayer.isPlaying) 2_000 else 0) } // «часы» основного ушли на 2 с
        build()
        runUntil { main.currentMediaItemIndex == 1 }
        assertTrue("кроссфейд не должен был стартовать", samples.none { it.phaseActive })
        assertTrue("перемоток призрака после заигрывания: ${userSeeksOnGhost()}",
            samples.firstOrNull { it.ghostPlaying }?.let { g -> userSeeksOnGhost().none { it.first > g.t } } ?: true)
        assertTrue(samples.all { it.mainVol == 1f || !it.ghostPlaying || it.ghostVol >= 0f })
        assertEquals(1f, main.volume, 1e-4f)
        assertFalse(ghostPlayer.isPlaying)
    }

    @Test fun `main not ready for 3s after the switch - ghost keeps sounding, not muted by the waiting timeout`() {
        mainSlowMs = 200 // трек B грузится 3 с: основной после переключения не READY
        build(slow = true)
        runUntil { main.currentMediaItemIndex == 1 }
        runUntil { !coordinator.isActive }
        val during = samples.filter { it.mainIdx == 1 && it.phaseActive && !it.mainPlaying && it.ghostPos < 19_800 }
        assertTrue("основной должен был недолго не играть (сэмплов ${during.size})", during.isNotEmpty())
        assertTrue("призрак замолчал, пока основной не готов: ${during.filter { !it.ghostPlaying || it.ghostVol < 0.5f }.take(3)}",
            during.all { it.ghostPlaying && it.ghostVol > 0.5f })
    }

    // ───── ручной кроссфейд ─────

    private fun skipNext() = coordinator.manualSwitch { main.seekToNextMediaItem() }

    private fun silentWindowsFrom(fromT: Long): List<Long> =
        samples.filter { it.t >= fromT }.dropWhile { !it.ghostPlaying }
            .takeWhile { it.phaseActive || it.ghostPlaying || coordinator.isManualPending }
            .filter { !((it.mainPlaying && it.mainVol > 0f) || (it.ghostPlaying && it.ghostVol > 0f)) }.map { it.t }

    @Test fun `manual next - ghost plays old tail, new track fades in within 2_5s, no silence`() {
        build()
        runUntil { main.isPlaying && main.currentPosition > 3_000 }
        val t0 = clock.elapsedRealtime()
        skipNext()
        runUntil { main.currentMediaItemIndex == 1 }
        val switchedAt = clock.elapsedRealtime()
        assertTrue("UI переключается быстро: ${switchedAt - t0}мс", switchedAt - t0 <= 600)
        runUntil { coordinator.isActive }
        runUntil { !coordinator.isActive }
        val end = clock.elapsedRealtime()
        assertTrue("весь переход ${end - t0}мс", end - t0 <= 3_800)
        val fading = samples.filter { it.t >= t0 && it.phaseActive && it.ghostPlaying && it.mainPlaying }
        assertTrue("оба звучат, сэмплов: ${fading.size}", fading.size >= 10)
        assertTrue("призрак играет хвост A с ~3с: ${fading.first().ghostPos}", fading.first().ghostPos in 2_800..4_500)
        assertEquals("тишина ${silentWindowsFrom(t0)}", emptyList<Long>(), silentWindowsFrom(t0))
        assertEquals(1f, main.volume, 1e-4f)
        assertFalse(ghostPlayer.isPlaying)
        assertEquals(1, main.currentMediaItemIndex)
    }

    @Test fun `triple rapid skip - single ghost, no silence, no double loud`() {
        build()
        main.addMediaItem(item(a, "c"))
        main.addMediaItem(item(b, "d"))
        runUntil { main.isPlaying && main.currentPosition > 3_000 }
        val t0 = clock.elapsedRealtime()
        skipNext()
        runUntil { clock.elapsedRealtime() >= t0 + 700 }
        skipNext()
        runUntil { clock.elapsedRealtime() >= t0 + 1_000 }
        skipNext()
        runUntil { main.currentMediaItemIndex == 3 }
        runUntil { !coordinator.isActive && !coordinator.isManualPending }
        assertEquals(3, main.currentMediaItemIndex)
        assertEquals(1f, main.volume, 1e-4f)
        assertFalse(ghostPlayer.isPlaying)
        val both = samples.filter { it.t >= t0 && it.ghostPlaying && it.mainPlaying }
        assertTrue("двойная громкость: ${both.filter { it.ghostVol * it.ghostVol + it.mainVol * it.mainVol > 1.1f }.take(3)}",
            both.none { it.ghostVol * it.ghostVol + it.mainVol * it.mainVol > 1.1f })
        // на каждом сэмпле звучит хотя бы один голос
        val silent = samples.filter { it.t >= t0 && it.t <= clock.elapsedRealtime() - 100 && it.mainIdx >= 0 }
            .dropWhile { !it.ghostPlaying }
            .filter { !((it.mainPlaying && it.mainVol > 0f) || (it.ghostPlaying && it.ghostVol > 0f)) }
        assertTrue("интервалы тишины: ${silent.map { it.t }}", silent.size <= 3) // допуск: одиночные 10мс-сэмплы при стыке буферизации
    }

    @Test fun `scrub inside the track does not crossfade`() {
        build()
        runUntil { main.isPlaying && main.currentPosition > 3_000 }
        val t0 = clock.elapsedRealtime()
        main.seekTo(10_000)
        runUntil { clock.elapsedRealtime() >= t0 + 2_000 }
        assertTrue(samples.filter { it.t >= t0 }.none { it.ghostPlaying && it.ghostVol > 0f })
        assertEquals(0, main.currentMediaItemIndex)
        assertFalse(coordinator.isActive)
    }

    @Test fun `manual skip while paused is instant`() {
        build()
        runUntil { main.isPlaying && main.currentPosition > 3_000 }
        main.pause()
        skipNext()
        assertEquals(1, main.currentMediaItemIndex)
        assertFalse(coordinator.isActive)
        assertFalse(coordinator.isManualPending)
        val t = clock.elapsedRealtime()
        runUntil { clock.elapsedRealtime() >= t + 1_000 }
        assertFalse(ghostPlayer.isPlaying)
        assertEquals(1f, main.volume, 1e-4f)
    }

    @Test fun `manual skip with crossfade off is instant`() {
        seconds = 0
        build()
        runUntil { main.isPlaying && main.currentPosition > 3_000 }
        skipNext()
        assertEquals(1, main.currentMediaItemIndex)
        assertFalse(coordinator.isManualPending)
    }

    @Test fun `ghost cannot start - instant switch`() {
        build(ghostBroken = true)
        runUntil { main.isPlaying && main.currentPosition > 3_000 }
        skipNext()
        runUntil { main.currentMediaItemIndex == 1 }
        assertFalse(coordinator.isActive)
        runUntil { !coordinator.isManualPending }
        assertEquals(1f, main.volume, 1e-4f)
    }

    @Test fun `manual skip during phase 1 of natural crossfade stays a crossfade - not a hard cut`() {
        build()
        runUntil { ghostPlayer.isPlaying && !coordinator.isActive && main.currentMediaItemIndex == 0 } // фаза 1: призрак запущен, основной звучит
        skipNext()
        // раньше cancel() сразу выполнял поставленное действие: основной мгновенно уходил на B и молчал
        assertEquals("переключение не должно быть мгновенным", 0, main.currentMediaItemIndex)
        assertTrue(coordinator.isManualPending || coordinator.isActive)
        val t0 = clock.elapsedRealtime()
        runUntil { main.currentMediaItemIndex == 1 }
        runUntil { !coordinator.isActive && !coordinator.isManualPending }
        assertEquals("тишина ${silentWindowsFrom(t0)}", emptyList<Long>(), silentWindowsFrom(t0))
        assertEquals(1f, main.volume, 1e-4f)
    }

    @Test fun `manual skip on slow network - old track does not play at full volume for long`() {
        mainSlowMs = 500 // B грузится заметно дольше 3 с
        build(slow = true)
        runUntil { main.isPlaying && main.currentPosition > 3_000 }
        skipNext()
        runUntil { main.currentMediaItemIndex == 1 }
        val switchedAt = clock.elapsedRealtime()
        runUntil { clock.elapsedRealtime() >= switchedAt + 4_000 }
        val late = samples.filter { it.t >= switchedAt + 3_600 && it.t <= switchedAt + 4_000 && it.ghostPlaying }
        assertTrue("призрак уже должен быть погашен: ${late.take(3)}", late.none { it.ghostVol > 0.1f })
        val early = samples.filter { it.t in (switchedAt + 500)..(switchedAt + 2_000) && it.ghostPlaying }
        assertTrue("в первые секунды призрак ещё звучит", early.isNotEmpty() && early.any { it.ghostVol > 0.9f })
    }
}
