package com.volna.music.desktop.player

import com.volna.music.desktop.audio.EngineEvent
import com.volna.music.desktop.di.AppContainer
import com.volna.music.desktop.log.AppLog
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.PlayerController
import com.volna.music.domain.QueueSource
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.SearchFilter
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.system.exitProcess

/**
 * Замер скорости старта (только для разработки, гость): холодный клик по треку и переход на подготовленный следующий.
 * java -Dlyra.dataDir=/tmp/x -cp … com.volna.music.desktop.player.PlaybackBenchKt [число треков]
 */
fun main(args: Array<String>): Unit = runBlocking {
    val n = args.getOrElse(0) { "5" }.toInt()
    val dataDir = System.getProperty("lyra.dataDir")?.let(::File)
    AppLog.init(File(dataDir ?: File(System.getProperty("java.io.tmpdir")), "logs").apply { mkdirs() })
    val c = AppContainer()
    c.settings.loaded.first { it }
    c.settings.update { it.copy(crossfadeSeconds = 0) }
    val music = c.registry.get<MusicRepository>()
    val tracks = listOf("daft punk get lucky", "queen bohemian rhapsody", "billie eilish bad guy", "imagine dragons believer", "adele hello", "coldplay yellow", "nirvana teen spirit", "the weeknd blinding lights")
        .take(n + 2).mapNotNull { q ->
            withTimeoutOrNull(30_000) { runCatching { music.search(q, SearchFilter.SONGS).sections.flatMap { it.items }.filterIsInstance<BrowseItem.TrackItem>().firstOrNull()?.track }.getOrNull() }
        }
    println("треков найдено: ${tracks.size}")
    val player = c.registry.get<PlayerController>()
    val started = java.util.concurrent.ConcurrentHashMap<String, Long>()
    val job = launch { c.audio.events.collect { if (it is EngineEvent.Started) started[it.trackId] = System.nanoTime() } }
    // 1) холодный клик по каждому из первых треков (по одному, очередь из одного трека)
    val cold = mutableListOf<Long>()
    for (t in tracks.take(n)) {
        val t0 = System.nanoTime()
        player.playQueue(listOf(t), 0, QueueSource.Other)
        val ok = withTimeoutOrNull(30_000) { while (started[t.videoId] == null || started[t.videoId]!! < t0) delay(5); true }
        val ms = if (ok == true) (started[t.videoId]!! - t0) / 1_000_000 else -1
        println("холодный старт «${t.title.take(30)}»: $ms мс")
        cold += ms
        delay(1500)
    }
    // 2) переход на подготовленный следующий: очередь из двух, перемотка к концу первого
    if (tracks.size >= n + 2) {
        val a = tracks[n]; val b = tracks[n + 1]
        player.playQueue(listOf(a, b), 0, QueueSource.Other)
        withTimeoutOrNull(30_000) { while (started[a.videoId] == null) delay(5) }
        delay(3000) // следующий подготовлен
        val d = player.state.value.durationMs
        val t0 = System.nanoTime()
        player.next()
        withTimeoutOrNull(30_000) { while ((started[b.videoId] ?: 0) < t0) delay(5) }
        println("ручной «следующий» на подготовленный: ${(started[b.videoId]!! - t0) / 1_000_000} мс (длительность a=$d)")
    }
    println("холодные старты, мс: $cold")
    job.cancel()
    c.close()
    exitProcess(0)
}
