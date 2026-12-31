package com.volna.music.desktop.audio

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class EngineTest {
    private lateinit var engine: DefaultAudioEngine
    private lateinit var factory: TestSinkFactory
    private val scope = CoroutineScope(Dispatchers.Default)
    private val events = CopyOnWriteArrayList<EngineEvent>()
    private val statuses = CopyOnWriteArrayList<EngineStatus>()
    private val logs = CopyOnWriteArrayList<String>()

    private val sink: TestSink get() { waitUntil(what = "sink") { factory.sinks.isNotEmpty() }; return factory.sink }

    @Before fun setUp() {
        assumeTrue("нужен ffmpeg для генерации файлов", Media.hasFfmpeg())
        warmUp()
        newEngine()
    }

    private fun newEngine(speed: Double = 10.0, latency: Int = 3360, failFirstAt: Long = -1) {
        if (this::engine.isInitialized) engine.close()
        val (e, f) = engineWith(speed, latency, failFirstAt) { logs += it }
        engine = e; factory = f
        scope.launch(start = CoroutineStart.UNDISPATCHED) { e.events.collect { events += it } }
        scope.launch(start = CoroutineStart.UNDISPATCHED) { e.state.collect { if (statuses.lastOrNull() != it.status) statuses += it.status } }
    }

    private companion object {
        @Volatile var warm = false
        /** Первая загрузка нативов FFmpeg занимает сотни миллисекунд: не должна влиять на тайминги тестов. */
        fun warmUp() {
            if (warm) return
            val dec = FfmpegDecoder(FakeBytes(Media.sine(440, 1.0, "webm").readBytes()))
            dec.open(); dec.next(); dec.close()
            val dec2 = FfmpegDecoder(FakeBytes(Media.sine(440, 1.0, "m4a").readBytes()))
            dec2.open(); dec2.next(); dec2.close()
            warm = true
        }
    }

    @After fun tearDown() {
        if (this::engine.isInitialized) engine.close()
        scope.cancel()
    }

    private fun threads() = Thread.getAllStackTraces().keys.filter { it.name.startsWith("lyra-audio") && it.isAlive }

    private fun waitEnded(id: String, timeout: Long = 20_000) =
        waitUntil(timeout, "Ended($id)") { events.any { it is EngineEvent.Ended && it.trackId == id } }

    private fun ended(id: String) = events.filterIsInstance<EngineEvent.Ended>().first { it.trackId == id }

    // ---------------------------------------------------------------- базовое воспроизведение

    @Test fun playsOpusToTheEndAndReportsEvents() {
        val t = track("a", Media.sine(440, 2.0, "webm"))
        engine.play(t)
        waitEnded("a")
        assertEquals(listOf("Started", "Ended"), events.map { it.javaClass.simpleName })
        assertEquals(2000.0, ended("a").playedMs.toDouble(), 60.0)
        waitUntil(what = "ENDED") { engine.state.value.status == EngineStatus.ENDED }
        val st = engine.state.value
        assertEquals("a", st.trackId)
        assertEquals("opus", st.codec)
        assertEquals(2000.0, st.durationMs!!.toDouble(), 60.0)
        assertNotNull(st.bitrateKbps)
        val m = sink.mono()
        assertEquals(440.0, zeroCrossFreq(m, 10_000, 48_000), 2.0)
        // тишина после конца: всего записано не сильно больше длительности трека
        assertTrue(m.size < 48_000 * 3)
    }

    @Test fun playsAacToTheEnd() {
        engine.play(track("a", Media.sine(1000, 2.0, "m4a")))
        waitEnded("a")
        assertEquals(1000.0, zeroCrossFreq(sink.mono(), 10_000, 48_000), 3.0)
        assertEquals("aac", engine.state.value.codec)
    }

    // ---------------------------------------------------------------- переходы

    private fun crossfadeCheck(ext: String) {
        newEngine(speed = 5.0)
        val a = Media.sine(440, 8.0, ext); val b = Media.sine(1000, 8.0, ext)
        engine.play(track("a", a))
        engine.setNext(track("b", b), crossfadeMs = 3000)
        waitEnded("b")
        val m = sink.mono()
        val startB = firstToneFrame(m, 1000.0, 0.01)
        assertTrue("B должен появиться ДО конца A (кроссфейд), startB=$startB", startB in 48_000 * 4 .. 48_000 * 6)
        val xfStart = startB // начало окна ≈ 8 с - 3 с = 5 с
        assertEquals(5.0, xfStart / 48000.0, 0.3)
        // в окне кроссфейда присутствуют оба тона
        val mid = xfStart + 72_000
        val ampA = toneAmp(m, mid - 2400, 4800, 440.0)
        val ampB = toneAmp(m, mid - 2400, 4800, 1000.0)
        assertEquals("равная мощность в середине: A", 0.354, ampA, 0.04) // 0.5 * cos(45°)
        assertEquals("равная мощность в середине: B", 0.354, ampB, 0.04)
        // нет провалов: RMS в окнах 10 мс по всему треку (от 0.2 с до конца B) не ниже -40 дБ относительно номинала
        val nominal = 0.5 / Math.sqrt(2.0)
        var minDb = 0.0
        var i = 9600
        val end = 48_000 * 129 / 10
        while (i + 480 < minOf(end, m.size)) { minDb = minOf(minDb, db(rms(m, i, 480) / nominal)); i += 480 }
        assertTrue("провал громкости $minDb дБ", minDb > -3.5) // равномерная мощность: суммарно ~const
        // нет скачков
        assertTrue("скачок ${maxJump(m, 9600, 48_000 * 15)}", maxJump(m, 9600, 48_000 * 129 / 10) < 0.12f)
        // B играет до конца целиком: на 2 с до конца B — чистый тон B
        assertEquals(1000.0, zeroCrossFreq(m, 48_000 * 115 / 10, 24_000), 4.0)
        assertEquals(listOf("Started:a", "Started:b", "Ended:a", "Ended:b"), events.map { e -> when (e) { is EngineEvent.Started -> "Started:${e.trackId}"; is EngineEvent.Ended -> "Ended:${e.trackId}"; else -> "?" } })
        assertEquals(8000.0, ended("a").playedMs.toDouble(), 80.0)
    }

    @Test fun naturalCrossfadeOpus() = crossfadeCheck("webm")
    @Test fun naturalCrossfadeAac() = crossfadeCheck("m4a")

    @Test fun gaplessAdvanceHasNoGapAndNoJump() {
        newEngine(speed = 5.0)
        engine.play(track("a", Media.sine(440, 3.0, "webm")))
        engine.setNext(track("b", Media.sine(1000, 3.0, "webm")))
        waitEnded("b")
        val m = sink.mono()
        val b0 = firstToneFrame(m, 1000.0, 0.2, win = 480)
        assertEquals("граница на 3.000 с", 3.0, b0 / 48000.0, 0.03)
        // вокруг границы непрерывный сигнал: ни одного окна 2 мс тише -20 дБ от номинала, ни скачков
        val nominal = 0.5 / Math.sqrt(2.0)
        for (i in (b0 - 2400) until (b0 + 2400) step 96) assertTrue("пустота около границы @$i", rms(m, i, 96) > nominal * 0.1)
        assertTrue("скачок ${maxJump(m, 9600, 48_000 * 6)}", maxJump(m, 9600, 48_000 * 6) < 0.12f)
        assertEquals(listOf("Started", "Started", "Ended", "Ended").size, events.size)
        // порядок: Ended(a) раньше Started(b) не обязателен, но оба до Ended(b)
        assertTrue(events.indexOfFirst { it is EngineEvent.Ended && it.trackId == "a" } < events.indexOfFirst { it is EngineEvent.Ended && it.trackId == "b" })
    }

    @Test fun slowNextTrackPlaysCurrentToTheEndThenStartsNext() {
        newEngine(speed = 4.0)
        val gate = FakeBytes.Gate(open = false)
        engine.play(track("a", Media.sine(440, 6.0, "webm")))
        engine.setNext(track("b", Media.sine(1000, 3.0, "webm"), gate = gate), crossfadeMs = 2000)
        // открываем B, когда до конца A меньше 1 с (окно кроссфейда уже прошло)
        waitUntil(what = "позиция > 5 с") { engine.state.value.positionMs > 5100 }
        gate.open = true
        waitEnded("b")
        val m = sink.mono()
        val b0 = firstToneFrame(m, 1000.0, 0.2, win = 480)
        // A звучит целиком (без затухания и без дыр) до 6.0 с, B стартует сразу после
        assertEquals(6.0, b0 / 48000.0, 0.05)
        val nominal = 0.5 / Math.sqrt(2.0)
        var i = 9600
        while (i + 480 < b0 - 960) { assertTrue("A затих @${i / 48}мс", rms(m, i, 480) > nominal * 0.9); i += 480 }
        assertTrue("скачок", maxJump(m, 9600, 48_000 * 9) < 0.12f)
    }

    @Test fun nextNotReadyEvenAtTheEndBuffersThenRecovers() {
        val gate = FakeBytes.Gate(open = false)
        engine.play(track("a", Media.sine(440, 2.0, "webm")))
        engine.setNext(track("b", Media.sine(1000, 2.0, "webm"), gate = gate))
        waitUntil(what = "BUFFERING на стыке") { engine.state.value.status == EngineStatus.BUFFERING && engine.state.value.trackId == "b" || events.any { it is EngineEvent.Ended && it.trackId == "a" } && engine.state.value.status == EngineStatus.BUFFERING }
        gate.open = true
        waitEnded("b")
        assertTrue(statuses.contains(EngineStatus.BUFFERING))
        assertTrue(firstToneFrame(sink.mono(), 1000.0, 0.2) > 0)
    }

    @Test fun rapidSkipsNeverClickAndNeverStackSources() {
        val files = listOf(300, 500, 700, 900, 1100, 1300).map { Media.sine(it, 10.0, "webm") }
        engine.play(track("t0", files[0]))
        waitUntil(what = "играет t0") { engine.state.value.status == EngineStatus.PLAYING }
        var maxThreads = 0
        for (k in 1..5) {
            engine.play(track("t$k", files[k]), crossfadeMs = if (k % 2 == 0) 0 else 800)
            Thread.sleep(15)
            maxThreads = maxOf(maxThreads, threads().count { it.name.startsWith("lyra-audio-src") })
        }
        waitUntil(what = "играет t5") { engine.state.value.trackId == "t5" && engine.state.value.status == EngineStatus.PLAYING }
        Thread.sleep(300)
        val m = sink.mono()
        waitUntil(what = "остался один декодер") { threads().count { it.name.startsWith("lyra-audio-src") } <= 1 }
        // максимум скачка по всей записи: синусы до 1300 Гц с амплитудой 0.5 дают шаг <= 0.085; запас на наложение хвоста и входа
        val jump = maxJump(m, 2400, m.size - 2400)
        assertTrue("щелчок: скачок $jump", jump < 0.2f)
        assertTrue("источников одновременно было слишком много: $maxThreads (<= 3 с учётом завершающегося)", maxThreads <= 3)
        // в конце играет t5
        assertEquals(1300.0, zeroCrossFreq(m, m.size - 24_000 - 2400, 24_000), 6.0)
    }

    @Test fun playOfThePreparedNextTrackReusesItsOpenDecoder() {
        val opens = java.util.concurrent.atomic.AtomicInteger()
        val f = Media.sine(1000, 10.0, "webm")
        engine.play(track("a", Media.sine(440, 20.0, "webm")))
        engine.setNext(track("b", f, onOpen = { opens.incrementAndGet() }))
        waitUntil(what = "b открыт и прогрет") { opens.get() == 1 }
        Thread.sleep(150)
        engine.play(track("b", f, onOpen = { opens.incrementAndGet() }))
        waitUntil(what = "b звучит") { events.any { it is EngineEvent.Started && it.trackId == "b" } }
        assertEquals("второй раз источник не открывали", 1, opens.get())
        waitUntil(what = "state b") { engine.state.value.trackId == "b" }
    }

    @Test fun manualCrossfadeStartsFromWhateverIsAudible() {
        engine.play(track("a", Media.sine(440, 10.0, "webm")))
        waitUntil(what = "играет") { engine.state.value.positionMs > 500 }
        engine.play(track("b", Media.sine(1000, 10.0, "webm")), crossfadeMs = 2000)
        waitUntil(what = "B слышен") { engine.state.value.trackId == "b" && engine.state.value.positionMs > 2500 }
        val m = sink.mono()
        val b0 = firstToneFrame(m, 1000.0, 0.02)
        val mid = b0 + 48_000
        assertEquals(0.354, toneAmp(m, mid - 2400, 4800, 440.0), 0.05)
        assertEquals(0.354, toneAmp(m, mid - 2400, 4800, 1000.0), 0.05)
        assertTrue(maxJump(m, 2400, b0 + 3 * 48_000) < 0.12f)
        assertTrue("нет Ended при ручной смене", events.none { it is EngineEvent.Ended })
    }

    // ---------------------------------------------------------------- перемотка

    private fun seekCheck(ext: String) {
        val f = SteppedMedia.make(ext, 12)
        newEngine(speed = 4.0)
        engine.play(track("s", f))
        waitUntil(what = "играет") { engine.state.value.positionMs > 300 }
        for ((target, seg, rest) in listOf(Triple(2250L, 2, 750L), Triple(5600L, 5, 400L), Triple(9970L, 9, 30L))) {
            val before = sink.frames.toInt()
            engine.seekTo(target)
            waitUntil(what = "после seek @$target") { engine.state.value.positionMs in (target - 100)..(target + 3000) && sink.frames > before + 48_000 / 2 }
            Thread.sleep(80)
            val m = sink.mono()
            val i0 = firstToneFrame(m, SteppedMedia.freq(seg), 0.2, from = before, win = 480)
            val i1 = firstToneFrame(m, SteppedMedia.freq(seg + 1), 0.2, from = maxOf(i0, 0), win = 480)
            assertTrue("сегмент $seg не найден после seek ($ext, $target)", i0 >= 0 && i1 >= 0)
            assertEquals("seek $target ($ext): точность до смены сегмента", rest.toDouble(), (i1 - i0) / 48.0, 50.0)
            // сегмент не должен начинаться раньше, чем seek (нет «хвоста» старого контента)
        }
    }

    @Test fun seekIsAccurateOpus() = seekCheck("webm")
    @Test fun seekIsAccurateAac() = seekCheck("m4a")

    @Test fun seekWhileBufferingAppliesAfterOpen() {
        val gate = FakeBytes.Gate(open = false)
        engine.play(track("s", SteppedMedia.make("webm", 12), gate = gate))
        Thread.sleep(100)
        assertEquals(EngineStatus.BUFFERING, engine.state.value.status)
        engine.seekTo(6200)
        Thread.sleep(50)
        gate.open = true
        waitUntil(what = "играет с 6 с") { engine.state.value.status == EngineStatus.PLAYING && engine.state.value.positionMs >= 7600 }
        val m = sink.mono()
        val i0 = firstToneFrame(m, SteppedMedia.freq(6), 0.2, win = 480)
        val i1 = firstToneFrame(m, SteppedMedia.freq(7), 0.2, from = i0, win = 480)
        assertTrue(i0 >= 0 && i1 >= 0)
        assertEquals(800.0, (i1 - i0) / 48.0, 50.0)
    }

    @Test fun seekNearTheEndEndsTheTrack() {
        engine.play(track("a", Media.sine(440, 6.0, "webm")))
        waitUntil(what = "играет") { engine.state.value.positionMs > 200 }
        engine.seekTo(5900)
        waitEnded("a")
        assertTrue("playedMs=${ended("a").playedMs}", ended("a").playedMs < 1500)
        engine.seekTo(100_000) // за пределами: не падает
    }

    // ---------------------------------------------------------------- сеть и ошибки

    @Test fun stalledNetworkShowsBufferingAndRecovers() {
        val f = Media.sine(440, 60.0, "webm")
        val gate = FakeBytes.Gate(open = true)
        // читаем до ~35% файла, затем заглохли
        engine.play(track("a", f, gate = gate, stallAfter = f.length() / 3).let { t ->
            EngineTrack(t.id, t.durationMs, t.gainDb) { gate.open = false; t.open() }
        })
        waitUntil(timeoutMs = 20_000, what = "BUFFERING из-за остановки сети") { engine.state.value.status == EngineStatus.BUFFERING && engine.state.value.positionMs > 5000 }
        val pos = engine.state.value.positionMs
        Thread.sleep(300)
        assertEquals(EngineStatus.BUFFERING, engine.state.value.status)
        assertEquals(pos.toDouble(), engine.state.value.positionMs.toDouble(), 100.0)
        gate.open = true
        waitUntil(what = "восстановились") { engine.state.value.status == EngineStatus.PLAYING && engine.state.value.positionMs > pos + 1000 }
        waitEnded("a", 60_000)
        // заглохшая сеть не «съела» звук: играли всё
        assertEquals(60_000.0, ended("a").playedMs.toDouble(), 150.0)
    }

    @Test fun readErrorFailsWithoutHanging() {
        val f = Media.sine(440, 30.0, "webm")
        engine.play(track("e", f, failAfter = f.length() / 2))
        waitUntil(what = "Failed") { events.any { it is EngineEvent.Failed } }
        val ev = events.filterIsInstance<EngineEvent.Failed>().single()
        assertEquals("e", ev.trackId)
        assertTrue(ev.message.isNotBlank())
        waitUntil(what = "ERROR") { engine.state.value.status == EngineStatus.ERROR }
        assertNotNull(engine.state.value.error)
    }

    @Test fun openErrorFails() {
        engine.play(EngineTrack("x", null, 0f) { throw java.io.IOException("нет сети") })
        waitUntil(what = "Failed") { events.any { it is EngineEvent.Failed } }
        assertEquals("нет сети", (events.first() as EngineEvent.Failed).message)
        waitUntil(what = "ERROR") { engine.state.value.status == EngineStatus.ERROR }
    }

    @Test fun garbageDataFails() {
        engine.play(EngineTrack("g", null, 0f) { FakeBytes(ByteArray(200_000) { (it * 31).toByte() }) })
        waitUntil(what = "Failed") { events.any { it is EngineEvent.Failed } }
    }

    @Test fun failedNextIsReportedAndCurrentContinues() {
        engine.play(track("a", Media.sine(440, 3.0, "webm")))
        engine.setNext(EngineTrack("bad", null, 0f) { throw java.io.IOException("boom") })
        waitUntil(what = "Failed(bad)") { events.any { it is EngineEvent.Failed && it.trackId == "bad" } }
        waitEnded("a")
        assertEquals(EngineStatus.ENDED, engine.state.value.status.let { waitUntil(what = "ENDED") { engine.state.value.status == EngineStatus.ENDED }; engine.state.value.status })
    }

    // ---------------------------------------------------------------- громкость, нормализация, пауза

    @Test fun boostedTrackDoesNotClip() {
        engine.play(track("a", Media.sine(440, 3.0, "webm", amp = 0.5), gainDb = 12f))
        waitEnded("a")
        val s = sink.snapshot()
        val peak = s.maxOf { Math.abs(it) }
        assertTrue("пик $peak", peak <= 1.0f)
        assertTrue("лимитер должен прижимать к потолку, пик $peak", peak > 0.9f)
        // громкость осталась высокой, а искажения малы: основной тон доминирует
        val m = sink.mono()
        val fund = toneAmp(m, 48_000, 9600, 440.0)
        assertTrue("основной тон $fund", fund > 0.9)
        assertTrue("2-я гармоника ${toneAmp(m, 48_000, 9600, 880.0)}", toneAmp(m, 48_000, 9600, 880.0) < 0.05)
    }

    @Test fun normalizationAppliesAndCanBeDisabled() {
        engine.setNormalization(true)
        engine.play(track("a", Media.sine(440, 6.0, "webm", amp = 0.2), gainDb = 6f))
        waitUntil(what = "играет") { engine.state.value.positionMs > 1500 }
        val m1 = sink.mono()
        assertEquals(0.2 * 1.995, toneAmp(m1, 48_000, 9600, 440.0), 0.02)
        val n = sink.frames.toInt()
        engine.setNormalization(false)
        waitUntil(what = "спад") { sink.frames > n + 48_000 }
        val m2 = sink.mono()
        assertEquals(0.2, toneAmp(m2, n + 24_000, 9600, 440.0), 0.02)
        assertTrue("плавно, без скачка", maxJump(m2, n - 4800, n + 24_000) < 0.05f)
    }

    @Test fun volumeRampsSmoothly() {
        engine.play(track("a", Media.sine(440, 8.0, "webm", amp = 0.8)))
        waitUntil(what = "играет") { engine.state.value.positionMs > 500 }
        val n = sink.frames.toInt()
        engine.setVolume(0.25f)
        waitUntil(what = "громкость") { sink.frames > n + 24_000 }
        val m = sink.mono()
        assertEquals(0.2, toneAmp(m, n + 12_000, 9600, 440.0), 0.02)
        assertTrue("скачок ${maxJump(m, n - 4800, n + 12_000)}", maxJump(m, n - 4800, n + 12_000) < 0.05f)
    }

    @Test fun pauseReactsFastAndDoesNotClick() {
        newEngine(speed = 2.0)
        engine.play(track("a", Media.sine(440, 20.0, "webm")))
        waitUntil(what = "играет") { engine.state.value.positionMs > 500 }
        val before = sink.frames.toInt()
        engine.pause()
        waitUntil(what = "PAUSED") { engine.state.value.status == EngineStatus.PAUSED }
        Thread.sleep(150)
        val m = sink.mono()
        // первое окно 5 мс, где звук стал тише -30 дБ после команды
        var silentAt = -1
        var i = before
        while (i + 240 < m.size) { if (rms(m, i, 240) < 0.354 * 0.03) { silentAt = i; break }; i += 240 }
        assertTrue(silentAt > 0)
        val reaction = (silentAt - before) / 48.0
        assertTrue("реакция паузы в произведённом потоке: $reaction мс (плюс аппаратная очередь ~70 мс)", reaction <= 40.0)
        assertTrue("щелчок на паузе ${maxJump(m, before, silentAt + 480)}", maxJump(m, before - 480, silentAt + 480) < 0.08f)
        val posPaused = engine.state.value.positionMs
        Thread.sleep(200)
        assertEquals(posPaused, engine.state.value.positionMs)
        engine.resume()
        waitUntil(what = "PLAYING") { engine.state.value.status == EngineStatus.PLAYING }
        assertTrue(maxJump(sink.mono(), before - 480, sink.frames.toInt()) < 0.08f)
    }

    @Test fun playedMsCountsOnlyRealPlayingTime() {
        engine.play(track("a", Media.sine(440, 6.0, "webm")))
        waitUntil(what = "играет") { engine.state.value.positionMs > 1000 }
        engine.pause()
        Thread.sleep(400)
        engine.resume()
        engine.seekTo(4000)
        waitEnded("a")
        // ~1 с до паузы + 2 с после перемотки (≈ 6 - 4)
        val played = ended("a").playedMs
        assertTrue("playedMs=$played", played in 2900..3900)
    }

    @Test fun positionIsWhatIsHeardNotWhatIsDecoded() {
        newEngine(speed = 20.0, latency = 48_000) // «аппаратная» очередь 1 с
        engine.play(track("a", Media.sine(440, 20.0, "webm")))
        var checked = 0
        waitUntil(what = "позиция растёт") {
            val st = engine.state.value
            val written = sink.frames
            if (st.status == EngineStatus.PLAYING && st.positionMs > 0) {
                // позиция не может опережать то, что уже вышло из очереди
                assertTrue("pos=${st.positionMs} written=${written / 48}", st.positionMs <= (written - 48_000) / 48 + 60)
                checked++
            }
            checked > 20 && st.positionMs > 1500
        }
    }

    @Test fun mixingLoopAllocatesLittle() {
        newEngine(speed = 10.0)
        engine.play(track("a", Media.sine(440, 40.0, "webm")))
        val mx = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        waitUntil(what = "играет") { engine.state.value.positionMs > 2000 }
        val th = Thread.getAllStackTraces().keys.first { it.name == "lyra-audio-mixer" }
        val a0 = mx.getThreadAllocatedBytes(th.id); val p0 = engine.state.value.positionMs
        waitUntil(what = "ещё 15 с звука") { engine.state.value.positionMs > p0 + 15_000 }
        val a1 = mx.getThreadAllocatedBytes(th.id); val p1 = engine.state.value.positionMs
        val perSec = (a1 - a0) / ((p1 - p0) / 1000.0)
        println("аллокации потока микшера: ${perSec.toLong()} байт на секунду звука")
        assertTrue("слишком много аллокаций: $perSec Б/с", perSec < 20_000)
    }

    @Test fun setNextNullClearsFollower() {
        engine.play(track("a", Media.sine(440, 2.0, "webm")))
        engine.setNext(track("b", Media.sine(1000, 2.0, "webm")))
        engine.setNext(null)
        waitEnded("a")
        waitUntil(what = "ENDED") { engine.state.value.status == EngineStatus.ENDED }
        Thread.sleep(100)
        assertTrue(events.none { it is EngineEvent.Started && it.trackId == "b" })
        assertTrue(firstToneFrame(sink.mono(), 1000.0, 0.1) < 0)
    }

    // ---------------------------------------------------------------- уровни

    @Test fun levelsAreComputedOnlyWhileCollected() {
        engine.play(track("a", Media.sine(100, 30.0, "webm")))
        waitUntil(what = "играет") { engine.state.value.positionMs > 1000 }
        assertEquals(Levels(0f, 0f, 0f), engine.levels.value)
        val got = CopyOnWriteArrayList<Levels>()
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) { engine.levels.collect { got += it } }
        waitUntil(what = "уровни") { got.size > 20 }
        job.cancel()
        val last = got.last { it.bass > 0f }
        assertTrue("бас ${last}", last.bass > 0.5f && last.mid < 0.3f && last.treble < 0.3f)
        // после отписки сбрасываются в ноль и больше не считаются
        waitUntil(what = "сброс") { engine.levels.value == Levels(0f, 0f, 0f) }
    }

    // ---------------------------------------------------------------- жизненный цикл

    @Test fun closeLeavesNoThreadsAndClosesBytes() {
        val opened = CopyOnWriteArrayList<FakeBytes>()
        val f = Media.sine(440, 30.0, "webm")
        engine.play(track("a", f, onOpen = { opened += it }))
        engine.setNext(track("b", f, onOpen = { opened += it }))
        waitUntil(what = "играет") { engine.state.value.positionMs > 500 }
        assertTrue(threads().isNotEmpty())
        engine.close()
        assertTrue("остались потоки: ${threads().map { it.name }}", threads().isEmpty())
        assertTrue(opened.size >= 2 && opened.all { it.closed })
        assertTrue(sink.closedFlag)
    }

    @Test fun closeUnblocksAStuckRead() {
        val gate = FakeBytes.Gate(open = false)
        engine.play(track("a", Media.sine(440, 5.0, "webm"), gate = gate))
        Thread.sleep(150)
        val t0 = System.nanoTime()
        engine.close()
        assertTrue("close завис", (System.nanoTime() - t0) / 1_000_000 < 3000)
        assertTrue(threads().isEmpty())
    }

    @Test fun stopGoesIdleWithoutClick() {
        engine.play(track("a", Media.sine(440, 20.0, "webm")))
        waitUntil(what = "играет") { engine.state.value.positionMs > 500 }
        val n = sink.frames.toInt()
        engine.stop()
        waitUntil(what = "IDLE") { engine.state.value.status == EngineStatus.IDLE }
        assertTrue(maxJump(sink.mono(), n - 480, sink.frames.toInt()) < 0.08f)
        assertNull(engine.state.value.trackId)
        waitUntil(what = "поток-декодер остановлен") { threads().none { it.name.startsWith("lyra-audio-src") } }
    }

    @Test fun deviceFailureContinuesOnTheNewDefault() {
        newEngine(failFirstAt = 48_000)
        engine.play(track("a", Media.sine(440, 10.0, "webm")))
        waitUntil(what = "переоткрыли вывод") { factory.sinks.size == 2 }
        waitUntil(what = "играет на новом") { factory.sinks[1].frames > 48_000 }
        assertEquals(EngineStatus.PLAYING, engine.state.value.status)
        assertTrue(logs.any { it.contains("вывод недоступен") })
        waitEnded("a")
    }

    @Test fun missingOutputIsReportedNotPlayedSilentlyAndRecoversOnPlay() {
        val f = FlakySinkFactory(); f.available = false
        val e = DefaultAudioEngine({ logs += it }, f)
        try {
            e.play(track("a", Media.sine(440, 20.0, "webm")))
            waitUntil(what = "ошибка вывода в состоянии") { e.state.value.outputError != null }
            val p0 = e.state.value.positionMs
            Thread.sleep(400)
            assertTrue("позиция не бежит без звука", e.state.value.positionMs - p0 < 100)
            assertNotEquals(EngineStatus.PLAYING, e.state.value.status)
            // команды остаются живыми
            e.setVolume(0.5f); e.pause()
            waitUntil(what = "пауза принята") { e.state.value.status == EngineStatus.PAUSED || e.state.value.outputError != null }
            // устройство вернулось; play() пробует открыть сразу, не дожидаясь 2 с
            f.available = true
            val t0 = System.nanoTime()
            e.play(track("b", Media.sine(440, 20.0, "webm")))
            waitUntil(what = "заиграло") { e.state.value.trackId == "b" && e.state.value.status == EngineStatus.PLAYING && e.state.value.positionMs > 300 }
            assertTrue("быстрее периодического повтора", (System.nanoTime() - t0) / 1_000_000 < 1_900)
            assertNull(e.state.value.outputError)
        } finally { e.close() }
    }

    @Test fun deviceThatDiesMidPlaybackIsRetriedPeriodically() {
        val f = FlakySinkFactory()
        val e = DefaultAudioEngine({ logs += it }, f)
        try {
            e.play(track("a", Media.sine(440, 30.0, "webm")))
            waitUntil(what = "играет") { e.state.value.positionMs > 500 }
            f.available = false
            f.sinks.last().failAtFrame(f.sinks.last().frames + 4_800)
            waitUntil(what = "ошибка вывода") { e.state.value.outputError != null }
            f.available = true
            waitUntil(5_000, "само вернулось через периодический повтор") { e.state.value.outputError == null && f.sinks.size >= 2 }
            val p = e.state.value.positionMs
            waitUntil(what = "позиция снова идёт") { e.state.value.positionMs > p + 300 }
        } finally { e.close() }
    }

    @Test fun closeIsBoundedEvenWhenTheSourceIsStuckInTheNetwork() {
        newEngine()
        engine.play(track("a", Media.sine(440, 20.0, "webm"), stallAfter = 20_000))
        waitUntil(what = "заиграл") { engine.state.value.status == EngineStatus.PLAYING || engine.state.value.status == EngineStatus.BUFFERING }
        val t0 = System.nanoTime()
        engine.close()
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue("close() занял $ms мс", ms < 3_000)
    }

    @Test fun outputsListDoesNotThrowOnRealJavaSound() {
        val list = JavaSoundSinkFactory { }.outputs()
        assertTrue(list.count { it.isDefault } <= 1)
    }

    @Test fun selectOutputSwapsSinkAndKeepsPlaying() {
        engine.play(track("a", Media.sine(440, 20.0, "webm")))
        waitUntil(what = "играет") { engine.state.value.positionMs > 500 }
        engine.selectOutput("test")
        waitUntil(what = "второй приёмник") { factory.sinks.size == 2 && factory.sinks[0].closedFlag }
        waitUntil(what = "играет на новом") { factory.sinks[1].frames > 48_000 }
        assertEquals(EngineStatus.PLAYING, engine.state.value.status)
        assertEquals(440.0, zeroCrossFreq(factory.sinks[1].mono(), 10_000, 24_000), 3.0)
    }

    // ---------------------------------------------------------------- обещанная длина расходится с потоком

    @Test fun streamLongerThanPromisedPlaysToTheEndWithoutFreezingThePosition() {
        engine.play(track("a", Media.sine(440, 8.0, "webm"), durationMs = 2_000))
        waitUntil(what = "позиция дальше обещанной длины") { engine.state.value.positionMs > 3_000 }
        assertEquals(8000.0, engine.state.value.durationMs!!.toDouble(), 100.0)
        engine.seekTo(6_500)
        waitUntil(what = "перемотка за обещанную длину") { engine.state.value.positionMs >= 6_500 }
        waitEnded("a")
    }

    @Test fun streamShorterThanPromisedReportsItsOwnLength() {
        engine.play(track("a", Media.sine(1000, 2.0, "m4a"), durationMs = 60_000))
        waitEnded("a")
        assertEquals(2000.0, engine.state.value.durationMs!!.toDouble(), 100.0)
    }

    @Test fun differenceWithinThreeSecondsKeepsThePromisedLength() {
        engine.play(track("a", Media.sine(440, 5.0, "webm"), durationMs = 3_000))
        waitEnded("a")
        assertEquals(3_000L, engine.state.value.durationMs)
        assertEquals(3_000L, engine.state.value.positionMs)
        assertEquals(5000.0, ended("a").playedMs.toDouble(), 100.0)
    }
}
