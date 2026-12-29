package com.volna.music.desktop.clip

import com.volna.music.desktop.audio.EngineState
import com.volna.music.domain.ClipResolver
import com.volna.music.domain.ClipStream
import com.volna.music.domain.PlayerState
import com.volna.music.domain.model.Track
import com.volna.music.player.source.RangeSource
import com.volna.music.player.source.RangeSourceRefresher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Клип на фоне: следит за играющим треком и держит не больше одного [ClipSession] на все места, где клип виден.
 * Работает, только пока клип есть где показать: настройка включена, окно на экране ([setWindowActive]) и интерфейс
 * сообщил, что его слой на виду ([setShown]: тема, экономия, программное рисование). Иначе ни сети, ни декодера.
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
    private val onFrame: (ptsMs: Long, clipMs: Long) -> Unit = { _, _ -> },
) : AutoCloseable {
    private val setting = MutableStateFlow(enabled)
    private val windowActive = MutableStateFlow(true)
    private val shown = MutableStateFlow(false)
    private val sessions: MutableSet<ClipSession> = ConcurrentHashMap.newKeySet()

    /** Настройка «Клип на фоне». */
    val enabled: StateFlow<Boolean> = setting.asStateFlow()

    fun setEnabled(value: Boolean) { setting.value = value }
    fun setWindowActive(value: Boolean) { windowActive.value = value }
    fun setShown(value: Boolean) { shown.value = value }

    private val job: Job = scope.launch {
        var wanted: Track? = null
        var current: Job? = null
        combine(setting, windowActive, shown, playback) { on, active, visible, state ->
            val track = state.current.takeIf { on && active && visible }
            // клип ищется, когда трек действительно запускают; пауза после этого его не убирает
            wanted = when {
                track == null -> null
                track.videoId == wanted?.videoId -> wanted
                else -> track.takeIf { state.isPlaying || state.isBuffering || audio().trackId == it.videoId }
            }
            wanted
        }.distinctUntilChanged { a, b -> a?.videoId == b?.videoId }.collect { track ->
            current?.cancel()
            surface.hide()
            current = launch { if (track != null) show(track) else { delay(FADE_MS); surface.release() } }
        }
    }

    private suspend fun show(track: Track) = coroutineScope {
        // прежний кадр нужен, пока гаснет
        launch { delay(FADE_MS); surface.release() }
        delay(startDelayMs) // быстрое перелистывание треков не должно запускать поиск на каждый
        var reopened = false
        while (true) {
            // поиск не удался (сеть, «вы не бот») — градиент; следующая попытка при следующем включении трека
            val stream = try {
                resolver().clip(track)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("клип: поиск не удался: ${e.javaClass.simpleName}")
                null
            } ?: break
            val session = session(track, stream)
            val error = try {
                session.start()
                session.failed.await()
            } finally {
                surface.hide(session)
                session.close()
                // уже остановившиеся потоки прежних сеансов; не ждём никого
                sessions.removeIf { it.finished }
            }
            // по новой ссылке оказался другой файл: открываем его с того же места, один раз
            if (!reopened && generateSequence(error) { it.cause }.any { it is ClipChangedException }) {
                reopened = true
                continue
            }
            // остальное (403 и по обновлённой ссылке, обрыв сети, битый файл) по кругу не повторяем
            resolver().invalidate(track.videoId)
            break
        }
    }

    private fun session(track: Track, stream: ClipStream): ClipSession {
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
        return ClipSession(stream, ClipBytes(client, stream.source(), refresher, chunkSize), clock::positionMs, surface, log, onFrame)
            .also { sessions += it }
    }

    private fun ClipStream.source() = RangeSource(url, requestHeaders, contentLength, chunkSize.toLong(), expiresAtMs)

    override fun close() {
        job.cancel()
        surface.hide()
        sessions.forEach { it.close() }
        sessions.forEach { it.join(500) }
        sessions.clear()
    }

    private class ClipChangedException : IOException("По новой ссылке другой файл")

    private companion object {
        const val FADE_MS = 800L
    }
}
