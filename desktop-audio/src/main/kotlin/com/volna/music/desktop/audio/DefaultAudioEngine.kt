package com.volna.music.desktop.audio

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.locks.LockSupport
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Движок: один поток микшера владеет всем состоянием микширования. Внешние вызовы ставят команды в очередь.
 *
 * Ключевые решения:
 *  - все треки микшируются в одном потоке сэмпл-в-сэмпл (48 кГц стерео float), кроссфейд равномерной мощности;
 *  - на любую смену источника «из головы» (ручной skip, seek, stop) старый звук дорисовывается коротким «хвостом»
 *    с линейным спадом (снимок из кольца, а не третий источник), новый входит с ramp 12 мс: щелчков нет;
 *  - позиция/события привязаны к тому, что проиграно устройством: маркеры по блокам + счётчик sink.playedFrames().
 */
internal class DefaultAudioEngine(
    private val log: (String) -> Unit,
    private val sinkFactory: SinkFactory,
) : AudioEngine {
    private val _state = MutableStateFlow(EngineState())
    override val state: StateFlow<EngineState> = _state.asStateFlow()
    private val _events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 256)
    override val events: SharedFlow<EngineEvent> = _events.asSharedFlow()
    private val _levels = MutableStateFlow(Levels(0f, 0f, 0f))
    override val levels: StateFlow<Levels> = _levels.asStateFlow()

    private val cmds = ConcurrentLinkedQueue<() -> Unit>()
    @Volatile private var closed = false
    private val live = java.util.concurrent.ConcurrentHashMap.newKeySet<Source>()
    private val janitorQ = LinkedBlockingQueue<Any>()
    private var srcCounter = 0
    private val poison = Any()

    @Volatile private var selectedOutput: String? = null

    // ---------------- состояние потока микшера ----------------
    private var cur: Source? = null
    private var out: Source? = null
    private var next: Source? = null
    private var nextXfFrames = 0
    private var fadeLen = 0
    private var fadePos = 0
    private var pendingLen = 0
    private var outEnvStart = 1f
    private var userPaused = false
    private var pauseG = 1f
    private var pauseT = 1f
    private var volG = 1f
    private var volT = 1f
    private var normalization = true
    private var idleStatus = ST_IDLE
    private var idleError: String? = null
    private var idleSrcClear = false
    private var endedPosFrames = 0L

    private val mix = FloatArray(BLOCK * 2)
    private val tmp = FloatArray(BLOCK * 2)
    private val tail = FloatArray(TAIL_FRAMES * 2)
    private val tailScratch = FloatArray(TAIL_FRAMES * 2)
    private var tailLen = 0
    private val limiter = Limiter()

    // маркеры блоков
    private val mCum = LongArray(MARKERS)
    private val mSrc = arrayOfNulls<Source>(MARKERS)
    private val mPos = LongArray(MARKERS)
    private val mStatus = IntArray(MARKERS)
    private val mBuf = IntArray(MARKERS)
    private val mClear = BooleanArray(MARKERS)
    private val mErr = arrayOfNulls<String>(MARKERS)
    private val mLv = FloatArray(MARKERS * 3)
    private val mHasLv = BooleanArray(MARKERS)
    private var mHead = 0L
    private var mTail = 0L
    private class PendingEvent(val cum: Long, val ev: EngineEvent)
    private val pendingEvents = ArrayDeque<PendingEvent>()
    private var cumWritten = 0L

    // снимок «слышимого»
    private var audId: String? = null
    private var audDur: Long? = null
    private var audCodec: String? = null
    private var audRate: Int? = null
    private var audBitrate: Int? = null
    private var audCum = 0L
    private var audPos = 0L
    private var audStatus = ST_IDLE
    private var audBuf = 0
    private var audErr: String? = null
    private var lastPublishNs = 0L

    // анализатор уровней
    private var analyzer: SpectrumAnalyzer? = null
    private val anaRing = FloatArray(SpectrumAnalyzer.SIZE)
    private val anaLinear = FloatArray(SpectrumAnalyzer.SIZE)
    private var anaWrite = 0
    private var anaCounter = 0
    private var levelsWasOn = false

    private val janitor = Thread({
        while (true) {
            val s = try { janitorQ.take() } catch (_: InterruptedException) { break }
            if (s === poison) break
            s as Source
            s.shutdown()
            if (!s.join(8000)) log("audio: поток источника не завершился за 8 с")
            live.remove(s)
        }
    }, "lyra-audio-janitor").apply { isDaemon = true; start() }

    /** Загрузка нативных библиотек FFmpeg заранее: первый трек не платит за неё сотнями миллисекунд. */
    private val warmup = Thread({ runCatching { FfmpegDecoder.preload() } }, "lyra-audio-warmup").apply { isDaemon = true; start() }

    private val mixer = Thread(::runMixer, "lyra-audio-mixer").apply { isDaemon = true; priority = Thread.MAX_PRIORITY; start() }

    // ---------------- публичный API ----------------

    override fun play(track: EngineTrack, startMs: Long, crossfadeMs: Int) = post { retryNow = true; doPlay(track, startMs.coerceAtLeast(0), crossfadeMs) }
    override fun setNext(track: EngineTrack?, crossfadeMs: Int) = post { doSetNext(track, crossfadeMs) }
    override fun pause() = post { if (cur != null || out != null) { userPaused = true; pauseT = 0f } }
    override fun resume() = post { userPaused = false; pauseT = 1f }
    override fun stop() = post { doStop() }
    override fun seekTo(positionMs: Long) = post { doSeek(positionMs) }
    override fun setVolume(volume: Float) = post { volT = volume.coerceIn(0f, 1f) }
    override fun setNormalization(enabled: Boolean) = post {
        normalization = enabled
        cur?.setNormalization(enabled); out?.setNormalization(enabled); next?.setNormalization(enabled)
    }
    override fun outputs(): List<OutputDevice> = sinkFactory.outputs()
    override fun selectOutput(id: String?) { selectedOutput = id; post { swapSink = true } }

    /** Закрытие ограничено по времени (все потоки демоны: если что-то застряло в сети или драйвере, процесс всё равно завершится). */
    override fun close() {
        if (closed) return
        closed = true
        val deadline = System.nanoTime() + CLOSE_BUDGET_NS
        fun left() = ((deadline - System.nanoTime()) / 1_000_000).coerceAtLeast(50)
        LockSupport.unpark(mixer)
        mixer.join(left().coerceAtMost(1_000))
        for (s in liveSnapshot()) s.shutdown()
        janitorQ.offer(poison)
        janitor.join(left().coerceAtMost(800))
        for (s in liveSnapshot()) s.join(left().coerceAtMost(200))
        if (mixer.isAlive || janitor.isAlive) log("audio: закрытие не уложилось в срок, потоки оставлены демонами")
        live.clear()
    }

    // ---------------- внутреннее ----------------

    private fun liveSnapshot(): List<Source> { val l = ArrayList<Source>(); for (s in live) l.add(s); return l }

    private fun post(c: () -> Unit) {
        if (closed) return
        cmds.add(c)
        LockSupport.unpark(mixer)
    }

    private fun newSource(track: EngineTrack, startMs: Long, fillFrames: Int): Source {
        val s = Source(track, startMs, log, ++srcCounter, normalization)
        s.fillLimitFrames = fillFrames
        live.add(s)
        return s
    }

    private fun release(s: Source?) { if (s != null) janitorQ.offer(s) }

    private fun emit(cum: Long, ev: EngineEvent) { pendingEvents.add(PendingEvent(cum, ev)) }

    private var swapSink = false

    private fun doPlay(track: EngineTrack, startMs: Long, xfadeMs: Int) {
        // Трек уже подготовлен как следующий (декодер открыт, данные в кольце): берём его, старт почти мгновенный
        val prepared = next?.takeIf { it.track.id == track.id && startMs == 0L && it.error == null }
        val src: Source
        if (prepared != null) {
            next = null; nextXfFrames = 0
            prepared.fillLimitFrames = Source.RING_FRAMES
            src = prepared
        } else {
            release(next); next = null; nextXfFrames = 0
            src = newSource(track, startMs, Source.RING_FRAMES)
        }
        idleStatus = ST_IDLE; idleError = null; idleSrcClear = false
        userPaused = false; pauseT = 1f
        val xf = min(max(xfadeMs, 0), MAX_FADE_MS) * 48
        if (xf > 0 && (cur != null || out != null)) {
            if (out != null && cur != null) { captureTail(out!!, gainOut()); release(out); out = null }
            val old = cur ?: out!!
            if (cur != null) {
                outEnvStart = if (fadeLen > 0) envIn() else 1f
                out = cur
            }
            old.natural = false
            cur = src
            fadePos = 0; fadeLen = 0; pendingLen = xf
        } else {
            cur?.let { captureTail(it, gainCur()); release(it) }
            out?.let { captureTail(it, gainOut()); release(it) }
            out = null; fadeLen = 0; fadePos = 0; pendingLen = 0
            cur = src
            src.rampG = 0f; src.rampT = 1f
        }
    }

    private fun doSetNext(track: EngineTrack?, xfadeMs: Int) {
        release(next); next = null
        if (track == null) { nextXfFrames = 0; return }
        val xf = min(max(xfadeMs, 0), MAX_FADE_MS)
        nextXfFrames = xf * 48
        next = newSource(track, 0, max(NEXT_FILL_MIN, nextXfFrames + 3 * 48_000).coerceAtMost(Source.RING_FRAMES - 8192))
    }

    private fun doSeek(ms: Long) {
        val c = cur ?: return
        var t = ms.coerceAtLeast(0)
        c.durationMs?.let { t = min(t, it) }
        if (pendingLen == 0) {
            if (!c.starving) captureTail(c, gainCur())
            out?.let { captureTail(it, gainOut()); release(it); out = null }
            fadeLen = 0; fadePos = 0
        }
        c.seek(t)
        c.rampG = 0f; c.rampT = 1f
    }

    private fun doStop() {
        cur?.let { captureTail(it, gainCur()); release(it) }
        out?.let { captureTail(it, gainOut()); release(it) }
        release(next)
        cur = null; out = null; next = null
        fadeLen = 0; fadePos = 0; pendingLen = 0
        idleStatus = ST_IDLE; idleError = null; idleSrcClear = true
        userPaused = false; pauseT = 1f
    }

    private fun envIn(): Float = if (fadeLen > 0) sin(PI.toFloat() / 2f * fadePos / fadeLen) else 1f
    private fun envOut(): Float = if (fadeLen > 0) outEnvStart * cos(PI.toFloat() / 2f * fadePos / fadeLen) else outEnvStart
    private fun gainCur(): Float { val c = cur ?: return 0f; return (if (out != null && fadeLen > 0) envIn() else 1f) * c.rampG * c.normG }
    private fun gainOut(): Float { val o = out ?: return 0f; return envOut() * o.rampG * o.normG }

    /** Снимок следующих кадров источника с линейным спадом gain -> 0: дорисовывает «хвост» вместо резкого обрыва. */
    private fun captureTail(s: Source, gain: Float) {
        val got = s.peek(tailScratch, TAIL_FRAMES)
        if (got <= 0 || gain == 0f) return
        for (i in 0 until got) {
            val g = gain * (1f - (i + 1).toFloat() / got)
            tail[i * 2] += tailScratch[i * 2] * g
            tail[i * 2 + 1] += tailScratch[i * 2 + 1] * g
        }
        tailLen = max(tailLen, got)
    }

    // ---------------- цикл микшера ----------------

    /** Устройство вывода не открыто: звук не идёт, позиция стоит, в состоянии [EngineState.outputError]. Повтор: раз в 2 с и сразу при play()/смене устройства. */
    @Volatile private var noDevice = false
    private var retryNow = true
    private var nextRetryNs = 0L

    private fun runMixer() {
        var sink: AudioSink? = null
        var sinkStarted = false
        fun dropSink(why: String) {
            log("audio: вывод недоступен ($why), буду пробовать открыть заново")
            runCatching { sink?.close() }
            sink = null; sinkStarted = false
            cumWritten = 0
            runCatching { flushMarkers(true) }
            noDevice = true
            retryNow = true
            nextRetryNs = 0L
        }
        try {
            while (!closed) {
                // Любой сбой одной итерации не должен убивать поток микшера
                try {
                    while (true) { val c = cmds.poll() ?: break; try { c.invoke() } catch (t: Throwable) { log("audio: сбой команды ${t.javaClass.simpleName}: ${t.message}") } }
                    if (swapSink) {
                        swapSink = false
                        runCatching { flushMarkers(true) }
                        runCatching { sink?.close() }
                        sink = null; sinkStarted = false; cumWritten = 0
                        retryNow = true
                    }
                    if (sink == null) {
                        val now = System.nanoTime()
                        if (retryNow || now >= nextRetryNs) {
                            retryNow = false
                            nextRetryNs = now + OUTPUT_RETRY_NS
                            sink = tryOpenSink()
                            if (sink != null) { noDevice = false; sinkStarted = false; cumWritten = 0 } else noDevice = true
                        }
                        if (sink == null) {
                            // без устройства: позиция стоит, команды обрабатываются, состояние сообщает причину
                            runCatching { flushMarkers(true) }
                            publish(0, force = true)
                            LockSupport.parkNanos(this, 50_000_000)
                            continue
                        }
                    }
                    val sk = sink!!
                    val idle = isIdle()
                    if (idle && mHead == mTail && pendingEvents.isEmpty()) {
                        // всё проиграно и играть нечего: останавливаем устройство и спим до команды
                        if (sinkStarted) { sk.stop(); sinkStarted = false }
                        publish(sk.playedFrames(), force = true)
                        if (_levels.value.let { it.bass != 0f || it.mid != 0f || it.treble != 0f }) _levels.value = Levels(0f, 0f, 0f)
                        LockSupport.parkNanos(this, 100_000_000)
                        continue
                    }
                    if (!sinkStarted) { sk.start(); sinkStarted = true }
                    renderBlock()
                    try {
                        sk.write(mix, BLOCK)
                    } catch (t: Throwable) {
                        if (closed) break
                        dropSink("${t.javaClass.simpleName}: ${t.message}")
                        continue
                    }
                    cumWritten += BLOCK
                    pump(sk.playedFrames())
                } catch (t: Throwable) {
                    if (closed) break
                    log("audio: сбой итерации микшера (${t.javaClass.simpleName}: ${t.message}), продолжаю")
                    if (sink != null && t is AudioSinkException) dropSink(t.message ?: "сбой")
                    LockSupport.parkNanos(20_000_000)
                }
            }
        } catch (t: Throwable) {
            log("audio: поток микшера упал: ${t.javaClass.simpleName}: ${t.message}")
            _state.value = _state.value.copy(status = EngineStatus.ERROR, error = t.message ?: t.javaClass.simpleName)
        } finally {
            runCatching { sink?.close() }
            release(cur); release(out); release(next)
            cur = null; out = null; next = null
        }
    }

    private var lastSinkError: String? = null

    private fun tryOpenSink(): AudioSink? = try {
        sinkFactory.create(selectedOutput).also {
            if (lastSinkError != null) log("audio: вывод снова доступен")
            lastSinkError = null
        }
    } catch (t: Throwable) {
        val reason = "${t.javaClass.simpleName}: ${t.message}"
        // не засорять журнал: одно сообщение, пока причина не изменилась
        if (reason != lastSinkError) log("audio: не удалось открыть вывод ($reason)")
        lastSinkError = reason
        null
    }

    private fun isIdle(): Boolean {
        if (tailLen > 0) return false
        if (cur == null && out == null) return true
        return userPaused && pauseG == 0f && pauseT == 0f
    }

    private fun renderBlock() {
        val cumBase = cumWritten
        java.util.Arrays.fill(mix, 0, BLOCK * 2, 0f)
        // хвост предыдущей смены источника
        if (tailLen > 0) {
            val n = min(tailLen, BLOCK)
            for (i in 0 until n * 2) mix[i] += tail[i]
            tailLen -= n
            if (tailLen > 0) System.arraycopy(tail, n * 2, tail, 0, tailLen * 2)
            java.util.Arrays.fill(tail, tailLen * 2, (tailLen + n) * 2, 0f)
        }
        // следующий трек, упавший ещё до подхода к нему: сообщаем сразу
        next?.let { n ->
            if (n.failed()) {
                emit(cumBase, EngineEvent.Failed(n.track.id, n.error ?: "ошибка"))
                release(n); next = null; nextXfFrames = 0
            }
        }
        val pauseFrom = pauseG
        val pauseTo = pauseT
        var underrun = false
        var consumedCur = 0
        val consume = pauseFrom > 0f || pauseTo > 0f
        var f = 0
        var guard = 0
        while (consume && f < BLOCK && guard++ < 64) {
            val c = cur
            // отложенный кроссфейд: ждём готовности нового трека, старый играет на полной громкости
            if (pendingLen > 0 && c != null) {
                if (c.failed()) { failCur(cumBase + f, c); break }
                if (c.ready()) { fadeLen = pendingLen; fadePos = 0; pendingLen = 0 }
            }
            if (c != null && c.failed()) { failCur(cumBase + f, c); break }
            if (c != null && c.starving && c.ready()) c.starving = false
            if (c != null && c.atEnd()) { handleCurEnd(cumBase + f, c); continue }
            val o = out
            var n = BLOCK - f
            var curPlays = false
            if (c != null && !c.starving) {
                val a = c.available()
                if (a == 0) {
                    if (c.error != null) { failCur(cumBase + f, c); break }
                    c.starving = true
                } else {
                    curPlays = true
                    n = min(n, a)
                    // точный момент старта естественного кроссфейда
                    if (c.eof && o == null && next != null && nextXfFrames > 0 && pendingLen == 0) {
                        val rem = c.available()
                        if (rem > nextXfFrames) n = min(n, rem - nextXfFrames)
                        else if (tryStartNaturalFade(rem)) continue
                    }
                }
            }
            if (c != null && c.starving) underrun = true
            var outPlays = false
            if (o != null) {
                val oa = o.available()
                if (oa == 0) {
                    if (o.atEnd() || o.failed()) { dropOut(cumBase + f); continue }
                } else {
                    outPlays = true
                    n = min(n, oa)
                }
                if (fadeLen > 0 && curPlays) n = min(n, fadeLen - fadePos)
            }
            if (!curPlays && !outPlays) break
            if (n <= 0) break
            val fading = fadeLen > 0 && o != null && curPlays
            if (outPlays) mixSource(o!!, n, f, if (fading) ENV_OUT else ENV_HOLD_OUT)
            if (curPlays) {
                mixSource(c!!, n, f, if (fading) ENV_IN else ENV_NONE)
                if (!c.startedEmitted) {
                    c.startedEmitted = true
                    emit(cumBase + f, EngineEvent.Started(c.track.id))
                }
                c.posFrames += n
                c.playedFrames += n
                consumedCur += n
                if (fading) fadePos += n
            }
            if (outPlays) o!!.playedFrames += n
            f += n
            if (fading && fadePos >= fadeLen) dropOut(cumBase + f)
        }
        if (consume && f < BLOCK && cur != null && cur!!.starving) underrun = true

        // мастер: пауза и громкость (плавно), затем лимитер
        var pg = pauseG
        var vg = volG
        val pStep = (pauseTo - pauseFrom) / BLOCK
        for (i in 0 until BLOCK) {
            pg += pStep
            vg = if (vg < volT) min(volT, vg + VOL_STEP) else max(volT, vg - VOL_STEP)
            val g = pg * vg
            mix[i * 2] *= g
            mix[i * 2 + 1] *= g
        }
        pauseG = pauseTo
        volG = vg
        limiter.process(mix, BLOCK)

        // маркер блока
        val status = when {
            cur != null || out != null -> when {
                userPaused -> ST_PAUSED
                underrun || pendingLen > 0 || (cur?.starving == true) -> ST_BUFFERING
                else -> ST_PLAYING
            }
            else -> idleStatus
        }
        pushMarker(cumBase + BLOCK, status, consumedCur)
    }

    private fun pushMarker(cum: Long, status: Int, @Suppress("UNUSED_PARAMETER") consumed: Int) {
        if (mTail - mHead >= MARKERS) applyMarker(mHead++)
        val i = (mTail % MARKERS).toInt()
        val c = cur
        mCum[i] = cum
        mSrc[i] = c
        mPos[i] = c?.posFrames ?: endedPosFrames
        mStatus[i] = status
        mBuf[i] = ((c?.available() ?: 0) / 48)
        mClear[i] = idleSrcClear && c == null
        mErr[i] = if (status == ST_ERROR) idleError else null
        // уровни: только пока на StateFlow кто-то подписан
        mHasLv[i] = false
        if (_levels.subscriptionCount.value > 0) {
            levelsWasOn = true
            val an = analyzer ?: SpectrumAnalyzer(48_000).also { analyzer = it }
            for (k in 0 until BLOCK) {
                anaRing[anaWrite] = (mix[k * 2] + mix[k * 2 + 1]) * 0.5f
                anaWrite = (anaWrite + 1) and (SpectrumAnalyzer.SIZE - 1)
            }
            anaCounter += BLOCK
            if (anaCounter >= LEVEL_HOP) {
                anaCounter -= LEVEL_HOP
                for (k in 0 until SpectrumAnalyzer.SIZE) anaLinear[k] = anaRing[(anaWrite + k) and (SpectrumAnalyzer.SIZE - 1)]
                val lv = an.process(anaLinear)
                mLv[i * 3] = lv.bass; mLv[i * 3 + 1] = lv.mid; mLv[i * 3 + 2] = lv.treble
                mHasLv[i] = true
            }
        } else if (levelsWasOn) {
            levelsWasOn = false
            analyzer = null
            anaCounter = 0
            java.util.Arrays.fill(anaRing, 0f)
            _levels.value = Levels(0f, 0f, 0f)
        }
        mTail++
        idleSrcClear = false
    }

    /** Микширует [n] кадров источника в mix[f..] с огибающей. */
    private fun mixSource(s: Source, n: Int, f: Int, env: Int) {
        val got = s.read(tmp, n)
        var rg = s.rampG
        val rt = s.rampT
        var ng = s.normG
        val nt = s.normT
        val half = (PI / 2.0).toFloat()
        val lenInv = if (fadeLen > 0) 1f / fadeLen else 0f
        for (i in 0 until got) {
            if (rg != rt) rg = if (rg < rt) min(rt, rg + RAMP_STEP) else max(rt, rg - RAMP_STEP)
            if (ng != nt) ng = if (ng < nt) min(nt, ng + NORM_STEP) else max(nt, ng - NORM_STEP)
            val e = when (env) {
                ENV_IN -> sin(half * (fadePos + i) * lenInv)
                ENV_OUT -> outEnvStart * cos(half * (fadePos + i) * lenInv)
                ENV_HOLD_OUT -> if (fadeLen > 0) outEnvStart * cos(half * fadePos * lenInv) else outEnvStart
                else -> 1f
            }
            val g = e * rg * ng
            val o = (f + i) * 2
            mix[o] += tmp[i * 2] * g
            mix[o + 1] += tmp[i * 2 + 1] * g
        }
        s.rampG = rg
        s.normG = ng
    }

    private fun tryStartNaturalFade(rem: Int): Boolean {
        val nx = next ?: return false
        if (nx.failed()) {
            emit(cumWritten, EngineEvent.Failed(nx.track.id, nx.error ?: "ошибка"))
            release(nx); next = null; nextXfFrames = 0
            return true
        }
        // кроссфейд только если следующий трек готов к моменту начала окна; опоздал — доигрываем текущий до конца без затухания
        if (!nx.ready()) return false
        if (rem < nextXfFrames - BLOCK) return false
        val len = min(nextXfFrames, rem)
        if (len < MIN_FADE_FRAMES) return false
        val c = cur!!
        c.natural = true
        out = c
        outEnvStart = 1f
        cur = nx
        nx.fillLimitFrames = Source.RING_FRAMES
        next = null; nextXfFrames = 0
        fadeLen = len; fadePos = 0
        return true
    }

    private fun dropOut(cum: Long) {
        val o = out ?: return
        if (fadeLen > 0) {
            // кроссфейд оборвался раньше срока: вход нового плавно доводим до единицы
            val c = cur
            if (c != null && fadePos < fadeLen) c.rampG = min(c.rampG, envIn())
        }
        if (o.natural) emit(cum, EngineEvent.Ended(o.track.id, o.playedFrames / 48))
        release(o)
        out = null; fadeLen = 0; fadePos = 0; pendingLen = 0
    }

    private fun handleCurEnd(cum: Long, c: Source) {
        if (out != null) dropOut(cum)
        emit(cum, EngineEvent.Ended(c.track.id, c.playedFrames / 48))
        endedPosFrames = c.posFrames
        release(c)
        cur = null
        fadeLen = 0; fadePos = 0; pendingLen = 0
        val nx = next
        next = null
        if (nx != null && !nx.failed()) {
            nx.fillLimitFrames = Source.RING_FRAMES
            nx.natural = true
            cur = nx
            nextXfFrames = 0
        } else {
            if (nx != null) {
                emit(cum, EngineEvent.Failed(nx.track.id, nx.error ?: "ошибка"))
                release(nx)
            }
            nextXfFrames = 0
            idleStatus = ST_ENDED
        }
    }

    private fun failCur(cum: Long, c: Source) {
        val msg = c.error ?: "ошибка воспроизведения"
        emit(cum, EngineEvent.Failed(c.track.id, msg))
        out?.let { captureTail(it, gainOut()); release(it) }
        out = null; fadeLen = 0; fadePos = 0; pendingLen = 0
        endedPosFrames = c.posFrames
        release(c)
        cur = null
        idleStatus = ST_ERROR; idleError = msg
    }

    // ---------------- маркеры, события, состояние ----------------

    private fun pump(heard: Long) {
        while (mHead != mTail && mCum[(mHead % MARKERS).toInt()] <= heard) applyMarker(mHead++)
        while (true) {
            val e = pendingEvents.peek() ?: break
            if (e.cum > heard) break
            pendingEvents.poll()
            _events.tryEmit(e.ev)
        }
        val now = System.nanoTime()
        if (now - lastPublishNs >= PUBLISH_NS) { lastPublishNs = now; publish(heard, false) }
    }

    private fun flushMarkers(all: Boolean) {
        while (mHead != mTail) applyMarker(mHead++)
        while (true) { val e = pendingEvents.poll() ?: break; _events.tryEmit(e.ev) }
    }

    private fun applyMarker(idx: Long) {
        val i = (idx % MARKERS).toInt()
        val s = mSrc[i]
        mSrc[i] = null
        if (s != null) {
            audId = s.track.id
            audDur = s.durationMs
            audCodec = s.codec; audRate = s.sampleRateHz; audBitrate = s.bitrateKbps
        } else if (mClear[i]) {
            audId = null; audDur = null; audCodec = null; audRate = null; audBitrate = null
        }
        audCum = mCum[i]; audPos = mPos[i]; audStatus = mStatus[i]; audBuf = mBuf[i]; audErr = mErr[i]
        if (mHasLv[i] && _levels.subscriptionCount.value > 0) _levels.value = Levels(mLv[i * 3], mLv[i * 3 + 1], mLv[i * 3 + 2])
    }

    private fun publish(heard: Long, force: Boolean) {
        if (force) { while (mHead != mTail) applyMarker(mHead++) }
        val status = when (audStatus) {
            ST_BUFFERING -> EngineStatus.BUFFERING
            ST_PLAYING -> if (noDevice) EngineStatus.BUFFERING else EngineStatus.PLAYING
            ST_PAUSED -> EngineStatus.PAUSED
            ST_ENDED -> EngineStatus.ENDED
            ST_ERROR -> EngineStatus.ERROR
            else -> EngineStatus.IDLE
        }
        var posFrames = audPos
        if (audStatus == ST_PLAYING && !noDevice && heard > audCum) posFrames += heard - audCum
        var posMs = (posFrames / 48).coerceAtLeast(0)
        // звук идёт заметно дальше длины (она неизвестна декодеру и занижена): позицию не держим, иначе это «зависание»
        audDur?.let { if (posMs <= it + Source.DURATION_SLACK_MS) posMs = min(posMs, it) }
        val st = EngineState(
            trackId = audId, status = status, positionMs = posMs, bufferedMs = audBuf.toLong(), durationMs = audDur,
            codec = audCodec, sampleRateHz = audRate, bitrateKbps = audBitrate, error = audErr,
            outputError = if (noDevice) NO_OUTPUT else null,
        )
        if (st != _state.value) _state.value = st
    }

    companion object {
        const val BLOCK = 480
        const val MARKERS = 1024
        const val TAIL_FRAMES = 576
        const val MAX_FADE_MS = 15_000
        const val MIN_FADE_FRAMES = 480
        const val NEXT_FILL_MIN = 8 * 48_000
        const val RAMP_STEP = 1f / TAIL_FRAMES
        const val NORM_STEP = 1f / 4800f
        const val VOL_STEP = 1f / 720f
        const val LEVEL_HOP = 1600
        const val PUBLISH_NS = 40_000_000L
        const val NO_OUTPUT = "нет устройства вывода"
        const val CLOSE_BUDGET_NS = 2_000_000_000L
        const val OUTPUT_RETRY_NS = 2_000_000_000L
        const val ST_IDLE = 0
        const val ST_BUFFERING = 1
        const val ST_PLAYING = 2
        const val ST_PAUSED = 3
        const val ST_ENDED = 4
        const val ST_ERROR = 5
        const val ENV_NONE = 0
        const val ENV_IN = 1
        const val ENV_OUT = 2
        const val ENV_HOLD_OUT = 3
    }
}

internal class NullSinkFactory(private val log: (String) -> Unit = {}) : SinkFactory {
    override fun outputs() = listOf(OutputDevice("null", "Без звука", true))
    override fun create(deviceId: String?): AudioSink = NullSink(log)
}

/** Беззвучный приёмник в реальном времени: запасной вариант, если устройство вывода не открылось. */
internal class NullSink(private val log: (String) -> Unit = {}) : AudioSink {
    private var gaps = 0
    private var written = 0L
    private var t0 = 0L
    override val latencyFrames = 0
    override fun start() { t0 = System.nanoTime() - written * 1_000_000_000L / 48_000 }
    override fun stop() {}
    override fun write(samples: FloatArray, frames: Int) {
        // настоящее устройство держит запас LINE_FRAMES: блок, опоздавший сильнее, был бы слышен как провал звука
        val late = System.nanoTime() - (t0 + written * 1_000_000_000L / 48_000)
        if (t0 != 0L && late > JavaSoundSink.LINE_FRAMES * 1_000_000_000L / 48_000) {
            OffMixerLog.post(log, "audio: провал вывода ${++gaps}: блок опоздал на ${late / 1_000_000} мс")
            t0 += late
        }
        written += frames
        val due = t0 + written * 1_000_000_000L / 48_000
        val wait = due - System.nanoTime()
        if (wait > 0) LockSupport.parkNanos(wait)
    }
    override fun playedFrames(): Long = written
    override fun close() {}
}
