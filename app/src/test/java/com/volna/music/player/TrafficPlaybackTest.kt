package com.volna.music.player

import android.content.Context
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.test.utils.FakeClock
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import com.volna.music.player.source.BufferPolicy
import com.volna.music.player.source.ChunkedHttpDataSource
import com.volna.music.player.source.RangeTestServer
import com.volna.music.player.source.StreamTicket
import com.volna.music.player.source.VolnaLoadControl
import com.volna.music.player.source.VolnaMediaSourceFactory
import com.volna.music.domain.model.AudioQuality
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/**
 * Трафик на настоящем ExoPlayer и локальном HTTP-сервере с Range: сколько байт запрошено/прочитано для трека,
 * пропущенного на 5-й секунде, «до» (10 МБ-куски + DefaultLoadControl) и «после» (политика буфера), и нет ли пауз.
 * Дорожка — PCM WAV 8 кГц/16 бит (16 КБ/с = 128 кбит/с, как реальный Opus), 240 с.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TrafficPlaybackTest {
    @get:Rule val codecs = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    private val context: Context = ApplicationProvider.getApplicationContext()
    /** Часы вручную: реальный HTTP-ввод-вывод идёт в своих потоках, автоперемотка времени обгоняла бы его. */
    private val clock = FakeClock(/* isAutoAdvancing = */ false)
    private val client = OkHttpClient()
    private val servers = ArrayList<RangeTestServer>()
    private var player: ExoPlayer? = null

    @After fun tearDown() { player?.release(); servers.forEach { it.close() } }

    /** Двигаем часы по 20 мс, давая загрузчику реальное время на сетевой ввод-вывод. */
    private fun runUntil(maxFakeMs: Long = 120_000, cond: () -> Boolean) {
        var spent = 0L
        while (!cond()) {
            check(spent < maxFakeMs) { "условие не достигнуто за ${maxFakeMs} мс игрового времени" }
            clock.advanceTime(20)
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(2)
            spent += 20
        }
    }

    private fun wav(sec: Int): ByteArray {
        val rate = 8000; val n = rate * sec
        val bb = ByteBuffer.allocate(44 + n * 2).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray()).putInt(36 + n * 2).put("WAVE".toByteArray()).put("fmt ".toByteArray())
        bb.putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        bb.put("data".toByteArray()).putInt(n * 2)
        for (i in 0 until n) bb.putShort((sin(2 * PI * 440 * i / rate) * 8000).toInt().toShort())
        return bb.array()
    }

    /** Источник, считающий прочитанные байты и подставляющий билет (битрейт/размер) как это делает VolnaDataSpecResolver. */
    private class Counting(
        private val inner: ChunkedHttpDataSource, private val total: Long, private val bps: Long, private val bytes: java.util.concurrent.atomic.AtomicLong,
    ) : DataSource by inner {
        override fun open(dataSpec: DataSpec): Long = inner.open(
            if (bps > 0) dataSpec.buildUpon().setCustomData(
                StreamTicket("t", AudioQuality.NORMAL, 251, total, 10L * 1024 * 1024, 0, bytesPerSecond = bps),
            ).build() else dataSpec,
        )
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            inner.read(buffer, offset, length).also { if (it > 0) bytes.addAndGet(it.toLong()) }
    }

    private class Result(val requested: Long, val read: Long, val requests: Int)

    /** Играет трек A (240 с) до [skipAtMs], затем «пропуск» на B; считает трафик по A. */
    private fun skipScenario(after: Boolean, mode: BufferPolicy.Mode, wave: Boolean, skipAtMs: Long = 5_000): Result {
        val a = RangeTestServer(wav(240)).also { servers += it }
        val b = RangeTestServer(wav(240)).also { servers += it }
        val readA = java.util.concurrent.atomic.AtomicLong()
        val readB = java.util.concurrent.atomic.AtomicLong()
        fun factory(read: java.util.concurrent.atomic.AtomicLong, total: Long) = DataSource.Factory {
            Counting(ChunkedHttpDataSource(client, null, traffic = if (after) ({ mode }) else null), total, if (after) 16_000 else 0, read)
        }
        // у каждой дорожки свой источник: определяем по хосту/порту
        val portA = a.url().substringAfter("://").substringBefore("/")
        val dsf = DataSource.Factory {
            object : DataSource {
                private var cur: DataSource? = null
                private val listeners = ArrayList<androidx.media3.datasource.TransferListener>()
                override fun addTransferListener(l: androidx.media3.datasource.TransferListener) { listeners += l }
                override fun open(dataSpec: DataSpec): Long {
                    val isA = dataSpec.uri.authority == portA
                    cur = factory(if (isA) readA else readB, (if (isA) 240 * 16_000L + 44 else 240 * 16_000L + 44)).createDataSource()
                    listeners.forEach { cur!!.addTransferListener(it) }
                    return cur!!.open(dataSpec)
                }
                override fun read(buffer: ByteArray, offset: Int, length: Int) = cur!!.read(buffer, offset, length)
                override fun getUri() = cur?.uri
                override fun getResponseHeaders() = cur?.responseHeaders ?: emptyMap()
                override fun close() { cur?.close() }
            }
        }
        val builder = TestExoPlayerBuilder(context).setClock(clock)
        if (after) {
            builder.setMediaSourceFactory(VolnaMediaSourceFactory(dsf) as MediaSource.Factory)
            builder.setLoadControl(VolnaLoadControl({ mode }, waveActive = { wave }))
        } else {
            builder.setMediaSourceFactory(DefaultMediaSourceFactory(dsf))
            builder.setLoadControl(DefaultLoadControl())
        }
        val p = builder.build().also { player = it }
        p.setMediaItems(listOf(
            MediaItem.fromUri(a.url("/a.wav")),
            MediaItem.fromUri(b.url("/b.wav")),
        ))
        p.prepare(); p.play()
        runUntil { p.currentMediaItemIndex == 0 && p.currentPosition >= skipAtMs }
        p.seekToNextMediaItem()
        // дать загрузчику A остановиться
        runUntil { p.currentMediaItemIndex == 1 && p.isPlaying }
        Thread.sleep(300)
        val requestedA = a.rangeHeaders.filterNotNull().sumOf { h ->
            val m = Regex("bytes=(\\d+)-(\\d+)").matchEntire(h)!!
            minOf(m.groupValues[2].toLong(), 240 * 16_000L + 43) - m.groupValues[1].toLong() + 1 // не дальше конца файла
        }
        return Result(requestedA, readA.get(), a.rangeHeaders.size)
    }

    private fun report(label: String, r: Result) =
        println("TRAFFIC $label: Range-запросов=${r.requests}, запрошено=${r.requested / 1024} КБ, прочитано плеером=${r.read / 1024} КБ")

    @Test fun `skip at 5th second - mobile - after is several times less than before`() {
        val before = skipScenario(after = false, mode = BufferPolicy.Mode(false, true), wave = true)
        tearDown(); servers.clear(); player = null
        val after = skipScenario(after = true, mode = BufferPolicy.Mode(false, true), wave = true)
        report("ДО   (куски 10 МБ, буфер 50 с)", before)
        report("ПОСЛЕ (мобильная, экономия, волна)", after)
        assertTrue("запрошено до=${before.requested} после=${after.requested}", after.requested * 4 <= before.requested)
        assertTrue("прочитано до=${before.read} после=${after.read}", after.read * 3 <= before.read)
    }

    @Test fun `skip at 5th second - wifi`() {
        val after = skipScenario(after = true, mode = BufferPolicy.Mode(true, true), wave = false)
        report("ПОСЛЕ (Wi-Fi, не волна)", after)
        assertTrue("прочитано ${after.read}", after.read <= 16_000L * (45 + 5 + 3)) // 45 с буфера + 5 с проиграно + гранулярность
    }

    @Test fun `normal listening - no rebuffering on mobile with the 15 s limit`() {
        val a = RangeTestServer(wav(240)).also { servers += it }
        val dsf = DataSource.Factory {
            Counting(ChunkedHttpDataSource(client, null, traffic = { BufferPolicy.Mode(false, true) }), 240 * 16_000L + 44, 16_000, java.util.concurrent.atomic.AtomicLong())
        }
        val p = TestExoPlayerBuilder(context).setClock(clock)
            .setMediaSourceFactory(VolnaMediaSourceFactory(dsf))
            .setLoadControl(VolnaLoadControl({ BufferPolicy.Mode(false, true) }, { true }))
            .build().also { player = it }
        var rebuffers = 0
        var started = false
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) started = true
                if (state == Player.STATE_BUFFERING && started) rebuffers++
            }
        })
        p.setMediaItem(MediaItem.fromUri(a.url("/a.wav")))
        p.prepare(); p.play()
        runUntil(400_000) { p.currentPosition >= 90_000 }
        assertEquals("пауз буферизации при обычном прослушивании", 0, rebuffers)
        val ahead = p.bufferedPosition - p.currentPosition
        assertTrue("буфер вперёд на мобильной ≤ 15 с (+допуск куска): $ahead", ahead <= 15_000 + 3_000)
    }
}
