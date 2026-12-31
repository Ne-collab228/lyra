package com.volna.music.desktop.clip

import com.volna.music.desktop.audio.EngineState
import com.volna.music.domain.ClipCheck
import com.volna.music.domain.ClipResolver
import com.volna.music.domain.ClipStream
import com.volna.music.domain.PlayerState
import com.volna.music.domain.model.Track
import com.volna.music.player.source.RangeSource
import com.volna.music.player.source.RangeSourceRefresher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Клип на фоне: следит за играющим треком и держит не больше одного [ClipSession] на все места, где клип виден.
 * Работает, только пока клип есть где показать: настройка включена, окно на экране ([setWindowActive]), интерфейс
 * сообщил, что его слой на виду ([setShown]: экран, тема, экономия, графика), и снаружи ничего не мешает ([outside]:
 * компьютер заблокирован, монитор погашен, окно закрыто другим, лимитная сеть). Иначе ни сети, ни декодера.
 *
 * На каждый трек в журнал идёт строка с итогом: «показан», «клипа нет» или почему не показан. Адресов потоков в ней нет.
 */
class ClipController(
    private val scope: CoroutineScope,
    /** Берётся при каждом обращении: демо-режим подменяет привязку после создания контейнера. */
    private val resolver: () -> ClipResolver,
    private val client: Call.Factory,
    private val playback: StateFlow<PlayerState>,
    private val audio: () -> EngineState,
    private val log: (String) -> Unit,
    enabled: Boolean = true,
    val surface: ClipSurface = ClipSurface(),
    private val startDelayMs: Long = 300,
    private val chunkSize: Int = ClipBytes.CHUNK,
    /** Причина снаружи приложения, по которой клип не нужен; null — нет. Опрашивается раз в [outsidePollMs] и по [recheck]. */
    private val outside: () -> String? = { null },
    private val outsidePollMs: Long = 2_000,
    /** Если кадра нет так долго, в журнал пишется, на чём стоим. */
    private val watchdogMs: Long = 15_000,
    /** Столько причина «негде показать» должна держаться при играющем треке, чтобы попасть в журнал. */
    private val blockedReportMs: Long = 2_000,
    /** Столько неточный клип ждёт сравнения звука, прежде чем показаться как есть. */
    private val alignWaitMs: Long = ALIGN_WAIT_MS,
    private val onFrame: (ptsMs: Long, clipMs: Long) -> Unit = { _, _ -> },
) : AutoCloseable {
    private val setting = MutableStateFlow(enabled)
    private val windowActive = MutableStateFlow(true)
    private val outsideReason = MutableStateFlow<String?>(null)
    /** Почему интерфейсу сейчас негде показать клип; null — есть где. */
    private val hiddenBecause = MutableStateFlow<String?>("окно ещё не готово")
    private val sessions: MutableSet<ClipSession> = ConcurrentHashMap.newKeySet()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var closed = false
    private var reportedTrack: String? = null
    private var lastLine: String? = null

    /** Настройка «Клип на фоне». */
    val enabled: StateFlow<Boolean> = setting.asStateFlow()

    fun setEnabled(value: Boolean) { setting.value = value }
    fun setWindowActive(value: Boolean) { windowActive.value = value; recheck() }
    fun setShown(shown: Boolean, why: String = "слой клипа скрыт") { hiddenBecause.value = if (shown) null else why }

    /** Опросить обстановку сейчас (окно получило или потеряло фокус). */
    fun recheck() { wake.trySend(Unit) }

    /** Что мешает показывать клип прямо сейчас; null — ничего. */
    private fun blocker(): String? = when {
        !setting.value -> "выключен в настройках"
        !windowActive.value -> "окно свёрнуто или в трее"
        else -> outsideReason.value ?: hiddenBecause.value
    }

    private fun away(): Boolean =
        setting.value && hiddenBecause.value == null && (!windowActive.value || outsideReason.value in WINDOW_REASONS)

    /** Итог по треку; та же строка подряд не повторяется. */
    @Synchronized
    private fun report(trackId: String, outcome: String) {
        reportedTrack = trackId
        val line = "клип $trackId: $outcome"
        if (line != lastLine) { lastLine = line; log(line) }
    }

    @Synchronized
    private fun reported(trackId: String) = reportedTrack == trackId

    private fun reason(e: Throwable): String {
        val text = e.message.orEmpty().replace(ADDRESS, "…").take(160)
        return e.javaClass.simpleName + if (text.isEmpty()) "" else " ($text)"
    }

    /** [expected] — трек есть и показу ничего не мешает: клип ему ещё могут найти, даже если он не запущен. */
    /** [away] — клипу мешает только само окно: см. [ClipSurface.away]. */
    private data class Want(val track: Track?, val blocked: Pair<String, String>?, val expected: Boolean, val away: Boolean)

    private val poller: Job = scope.launch(Dispatchers.IO) {
        while (isActive) {
            outsideReason.value = runCatching(outside).getOrNull()
            withTimeoutOrNull(outsidePollMs) { wake.receive() }
        }
    }

    private val job: Job = scope.launch {
        var wanted: Track? = null
        var current: Job? = null
        combine(setting, windowActive, outsideReason, hiddenBecause, playback) { _, _, _, _, state ->
            val blocker = blocker()
            val track = state.current
            val starting = state.isPlaying || state.isBuffering
            // клип ищется, когда трек действительно запускают; пауза после этого его не убирает
            wanted = when {
                track == null || blocker != null -> null
                track.videoId == wanted?.videoId -> wanted
                else -> track.takeIf { starting || audio().trackId == it.videoId }
            }
            Want(wanted, if (track != null && blocker != null && starting) track.videoId to blocker else null, track != null && blocker == null, track != null && away())
        }.distinctUntilChanged { a, b -> a.track?.videoId == b.track?.videoId && a.blocked == b.blocked && a.away == b.away }.collect { (track, blocked, expected, away) ->
            current?.cancel()
            surface.hide(searching = expected, away = away)
            current = launch {
                if (track != null) show(track) else {
                    delay(FADE_MS)
                    surface.release()
                    if (blocked != null) {
                        delay(blockedReportMs)
                        if (!reported(blocked.first)) report(blocked.first, "не показывается: ${blocked.second}")
                    }
                }
            }
        }
    }

    private suspend fun show(track: Track) = coroutineScope {
        // прежний кадр нужен, пока гаснет
        launch { delay(FADE_MS); surface.release() }
        val id = track.videoId
        val told = AtomicBoolean(false)
        fun tell(outcome: String) { told.set(true); report(id, outcome) }
        try {
            delay(startDelayMs) // быстрое перелистывание треков не должно запускать поиск на каждый
            var reopened = false
            while (true) {
                // поиск не удался (сеть, «вы не бот») — градиент; следующая попытка при следующем включении трека
                val stream = try {
                    resolver().clip(track)
                } catch (e: CancellationException) {
                    ensureActive() // отменили нас — ниже; чужую отмену внутри поиска молча не глотаем
                    tell("поиск прерван (${reason(e)})")
                    break
                } catch (e: Exception) {
                    tell("поиск не удался: ${reason(e)}")
                    break
                }
                if (stream == null) { tell("клипа нет"); break }
                // неточный клип сверяется по звуку: немного ждём, дольше — показываем и поправляем на ходу.
                // Кому без проверки показываться нельзя, тот ждёт ответа до конца
                val alignment = if (stream.loose) async { align(track, stream) } else null
                val early = alignment?.let {
                    if (stream.needsCheck) it.await() else withTimeoutOrNull(alignWaitMs) { it.await() }
                }
                if (early is ClipCheck.Hide) { tell("не показывается: ${early.reason}"); break }
                var timing = (early as? ClipCheck.Show)?.stream ?: stream
                var note = (early as? ClipCheck.Show)?.note
                val session = session(track, timing) { tell("показан ($it, ${syncLabel(timing, note)})") }
                val late = if (alignment != null && early == null) launch {
                    val found = alignment.await() as? ClipCheck.Show ?: return@launch
                    note = found.note
                    if (found.stream.audioSync) {
                        timing = found.stream
                        session.retime(found.stream)
                    }
                    if (session.shown) tell(
                        if (found.stream.audioSync) "синхронизирован (${syncLabel(found.stream, null)})" else syncLabel(timing, note),
                    )
                } else null
                val error = try {
                    session.start()
                    val watchdog = launch {
                        delay(watchdogMs)
                        if (!session.shown) tell("пока не показан: ${session.describe()}")
                    }
                    try { session.failed.await() } finally { watchdog.cancel() }
                } finally {
                    late?.cancel()
                    alignment?.cancel()
                    surface.hide(session)
                    session.close()
                    // уже остановившиеся потоки прежних сеансов; не ждём никого
                    sessions.removeIf { it.finished }
                }
                // по новой ссылке оказался другой файл: открываем его с того же места, один раз
                if (!reopened && generateSequence(error) { it.cause }.any { it is ClipChangedException }) {
                    reopened = true
                    surface.search()
                    continue
                }
                // остальное (403 и по обновлённой ссылке, обрыв сети, битый файл) по кругу не повторяем
                tell((if (session.shown) "прерван: " else "не открылся: ") + reason(error))
                resolver().invalidate(id)
                break
            }
            surface.giveUp()
        } catch (e: CancellationException) {
            if (!told.get()) tell("не успел показаться: " + if (closed) "выход" else blocker() ?: "сменился трек")
            throw e
        } catch (e: Throwable) {
            // ошибка одного трека не должна остановить клипы насовсем
            tell("ошибка: ${reason(e)}")
            surface.giveUp()
        }
    }

    private suspend fun align(track: Track, stream: ClipStream): ClipCheck = try {
        resolver().align(track, stream)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (stream.needsCheck) ClipCheck.Hide("проверка не удалась: ${reason(e)}") else ClipCheck.Show(stream)
    }

    /** Как клип идёт относительно песни — для журнала. */
    private fun syncLabel(stream: ClipStream, note: String?): String = when {
        stream.audioSync && stream.segments.isNotEmpty() -> {
            val first = stream.segments.first()
            "сдвиг ${first.clipStartMs - first.trackStartMs} мс по звуку" +
                if (stream.segments.size > 1) ", участков ${stream.segments.size}" else ""
        }
        stream.loose -> "без синхронизации" + if (note == null) "" else ": $note"
        else -> "точный"
    }

    private fun session(track: Track, stream: ClipStream, onShown: (String) -> Unit): ClipSession {
        val refresher = RangeSourceRefresher {
            val fresh = runBlocking {
                withTimeout(20_000) {
                    resolver().invalidate(track.videoId)
                    resolver().clip(track)
                }
            }
            // другой файл по новой ссылке дочитывать с того же места нельзя: сеанс откроется заново
            if (fresh == null) throw IOException("Ссылка на клип не обновилась")
            if (fresh.itag != stream.itag || fresh.contentLength != stream.contentLength) throw ClipChangedException()
            fresh.source()
        }
        val clock = AudioClock(track.videoId, audio)
        return ClipSession(stream, ClipBytes(client, stream.source(), refresher, chunkSize), clock::positionMs, surface, onShown, onFrame)
            .also { sessions += it }
    }

    private fun ClipStream.source() = RangeSource(url, requestHeaders, contentLength, chunkSize.toLong(), expiresAtMs)

    override fun close() {
        closed = true
        poller.cancel()
        job.cancel()
        surface.hide()
        sessions.forEach { it.close() }
        sessions.forEach { it.join(500) }
        sessions.clear()
    }

    private class ClipChangedException : IOException("По новой ссылке другой файл")

    private companion object {
        const val FADE_MS = 800L
        const val ALIGN_WAIT_MS = 2_500L
        /** Адреса из текстов ошибок в журнал не идут. */
        val ADDRESS = Regex("""\b(?:https?://|rr\d+---)\S+""")
    }
}
