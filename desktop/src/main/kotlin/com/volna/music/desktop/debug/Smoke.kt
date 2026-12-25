package com.volna.music.desktop.debug

import com.volna.music.desktop.AppPaths
import com.volna.music.desktop.di.AppContainer
import com.volna.music.desktop.log.AppLog
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.PlayerController
import com.volna.music.domain.QueueSource
import com.volna.music.domain.model.SearchFilter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.system.exitProcess

/**
 * Сквозная проверка без окна (только для разработки): гость → поиск → очередь из найденных треков → воспроизведение
 * с наложением треков, периодическая печать состояния и уровней сигнала (ненулевые уровни = в PCM есть звук).
 * Запуск: java -cp … com.volna.music.desktop.debug.SmokeKt "запрос" [секунд] [кроссфейд, с]
 */
fun main(args: Array<String>): Unit = runBlocking {
    AppLog.init(AppPaths.logsDir)
    val query = args.getOrElse(0) { "alan walker faded" }
    val seconds = args.getOrElse(1) { "60" }.toInt()
    val fade = args.getOrElse(2) { "4" }.toInt()
    val c = AppContainer()
    c.settings.loaded.first { it }
    c.settings.update { it.copy(crossfadeSeconds = fade) }
    val music = c.registry.get<MusicRepository>()
    val fromSearch = runCatching { withTimeout(30_000) { music.search(query, SearchFilter.SONGS).sections.flatMap { it.items }.filterIsInstance<com.volna.music.domain.model.BrowseItem.TrackItem>().map { it.track } } }
        .onFailure { println("поиск не удался (${it.javaClass.simpleName}); беру треки с главной") }.getOrNull().orEmpty()
    val tracks = fromSearch.ifEmpty {
        println("беру известные публичные треки по ссылке")
        listOf("9bZkp7q19f0", "kJQP7kiw5Fk", "JGwWNGJdvx8").mapNotNull { id -> runCatching { withTimeout(30_000) { music.track(id) } }.onFailure { println("track($id): ${it.javaClass.simpleName}") }.getOrNull() }
    }
    println("найдено треков: ${tracks.size}; первый: ${tracks.firstOrNull()?.title}")
    if (tracks.isEmpty()) exitProcess(2)
    val player = c.registry.get<PlayerController>()
    val levelsJob = launch { c.audio.levels.collect { } }
    player.playQueue(tracks.take(3), 0, QueueSource.Other)
    var maxLevel = 0f
    repeat(seconds) {
        delay(1000)
        // чтобы не ждать конец трека: через 6 с перематываем почти на конец и смотрим наложение со следующим
        if (it == 6) { val d = player.state.value.durationMs; println("перемотка к концу трека (длительность $d мс)"); player.seekTo(d - 9_000) }
        val s = player.state.value
        val e = c.audio.state.value
        val l = c.audio.levels.value
        maxLevel = maxOf(maxLevel, l.bass, l.mid, l.treble)
        println("t=${it + 1}с  idx=${s.currentIndex} «${s.current?.title?.take(24)}» play=${s.isPlaying} pos=${s.positionMs} dur=${s.durationMs} codec=${e.codec} ${e.bitrateKbps}kbps ${e.sampleRateHz}Hz status=${e.status} levels=%.2f/%.2f/%.2f err=${s.error}".format(l.bass, l.mid, l.treble))
    }
    println("максимальный уровень сигнала: $maxLevel")
    levelsJob.cancel()
    c.close()
    exitProcess(if (maxLevel > 0.001f) 0 else 3)
}
