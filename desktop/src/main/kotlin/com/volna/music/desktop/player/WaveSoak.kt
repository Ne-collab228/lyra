package com.volna.music.desktop.player

import com.volna.music.desktop.audio.EngineEvent
import com.volna.music.desktop.di.AppContainer
import com.volna.music.desktop.log.AppLog
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.PlayerController
import com.volna.music.domain.WaveSeed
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
 * Длинный прогон «Волны» гостем на настоящих треках (только для разработки): минимум N треков со смесью дослушиваний
 * (через перемотку к концу), пропусков, перемоток, паузы и «назад»; сторож ищет зависания (позиция не идёт при isPlaying).
 * В конце проверяет статистику и восстановление очереди после перезапуска.
 * java -Dlyra.dataDir=/tmp/x -cp … com.volna.music.desktop.player.WaveSoakKt [треков]
 */
fun main(args: Array<String>): Unit = runBlocking {
    val target = args.getOrElse(0) { "15" }.toInt()
    val restoreOnly = args.getOrNull(1) == "restore"
    val dataDir = File(System.getProperty("lyra.dataDir") ?: error("задайте -Dlyra.dataDir"))
    AppLog.init(File(dataDir, "logs").apply { mkdirs() })
    if (restoreOnly) { restoreCheck(dataDir); return@runBlocking }
    val c = AppContainer()
    c.settings.loaded.first { it }
    c.settings.update { it.copy(crossfadeSeconds = 3) }
    val music = c.registry.get<MusicRepository>()
    var seed: com.volna.music.domain.model.Track? = null
    for (attempt in 1..6) {
        seed = runCatching { withTimeoutOrNull(30_000) {
            music.search("daft punk get lucky", SearchFilter.SONGS).sections.flatMap { it.items }.filterIsInstance<BrowseItem.TrackItem>().firstOrNull()?.track
        } }.onFailure { println("поиск: ${it.javaClass.simpleName} ${it.message?.take(80)}") }.getOrNull()
        if (seed != null) break
        delay(30_000)
    }
    seed ?: run { println("поиск не дал трека"); exitProcess(2) }
    println("волна от трека «${seed.title}»")
    val player = c.registry.get<PlayerController>()
    val started = ArrayList<String>()
    val failed = ArrayList<String>()
    val ended = ArrayList<String>()
    launch { c.audio.events.collect { when (it) {
        is EngineEvent.Started -> synchronized(started) { started += it.trackId }
        is EngineEvent.Failed -> synchronized(failed) { failed += "${it.trackId}: ${it.message.take(80)}" }
        is EngineEvent.Ended -> synchronized(ended) { ended += it.trackId }
    } } }
    var hangs = 0
    var lastPos = -1L; var lastMove = System.nanoTime()
    launch {
        while (true) {
            delay(500)
            val s = player.state.value
            if (s.isPlaying && !s.isBuffering && s.positionMs != lastPos) { lastPos = s.positionMs; lastMove = System.nanoTime() }
            else if (!s.isPlaying || s.isBuffering && s.positionMs != lastPos) { lastPos = s.positionMs; lastMove = System.nanoTime() }
            if ((System.nanoTime() - lastMove) / 1_000_000_000 > 25) { hangs++; println("ЗАВИСАНИЕ: ${s.current?.title} pos=${s.positionMs} play=${s.isPlaying} buf=${s.isBuffering} err=${s.error}"); lastMove = System.nanoTime() }
        }
    }
    player.playWave(WaveSeed.ByTrack(seed), null)
    fun now() = System.nanoTime() / 1_000_000
    suspend fun until(timeoutMs: Long, cond: () -> Boolean): Boolean { val t0 = now(); while (now() - t0 < timeoutMs) { if (cond()) return true; delay(100) }; return false }
    var played = 0
    var step = 0
    val seen = LinkedHashSet<String>()
    while (played < target && step < target * 3) {
        step++
        if (!until(45_000) { player.state.value.isPlaying && player.state.value.durationMs > 0 && player.state.value.positionMs > 0 }) {
            println("трек не стартовал за 45 с (err=${player.state.value.error}); пропускаю"); player.next(); continue
        }
        val s0 = player.state.value
        val id = s0.current!!.videoId
        if (!seen.add(id)) { println("  (трек уже был, жду смены)"); until(15_000) { player.state.value.current?.videoId != id }; continue }
        played++
        val d = s0.durationMs
        val mode = (played - 1) % 5
        val t0 = now()
        print("#$played «${s0.current!!.title.take(28)}» (${d / 1000} с) режим=$mode: ")
        when (mode) {
            0 -> { delay(7_000); println("пропуск через 7 с"); player.next(); until(15_000) { player.state.value.current?.videoId != id } }
            1 -> { delay(33_000); player.seekTo((d - 7_000).coerceAtLeast(0)); until(40_000) { player.state.value.current?.videoId != id }; println("прослушано 33 с (засчитывается), затем дослушан до конца") }
            2 -> { delay(3_000); player.seekTo(d * 3 / 10); delay(4_000); player.seekTo(d * 6 / 10); delay(3_000); player.seekTo(d / 10); delay(3_000); println("перемотки 30%/60%/10%, пропуск"); player.next(); until(15_000) { player.state.value.current?.videoId != id } }
            3 -> { delay(5_000); player.togglePlayPause(); delay(2_000); player.togglePlayPause(); delay(4_000); player.seekTo((d - 6_000).coerceAtLeast(0)); until(40_000) { player.state.value.current?.videoId != id }; println("пауза, затем дослушан") }
            else -> { delay(4_000); println("перемотка к самому концу"); player.seekTo((d - 800).coerceAtLeast(0)); until(40_000) { player.state.value.current?.videoId != id } }
        }
        println("   -> ${(now() - t0) / 1000} с, следующий: ${player.state.value.current?.title?.take(28)} (ошибка: ${player.state.value.error})")
    }
    delay(3_000)
    val s = player.state.value
    println("итог: сыграно треков $played, Started=${started.size}, Ended=${ended.size}, Failed=${failed.size}, зависаний=$hangs")
    failed.forEach { println("  Failed: $it") }
    // статистика и волна записаны на диск
    c.close()
    val stats = File(dataDir, "files/stats.json")
    println("stats.json: ${if (stats.exists()) stats.length() else -1} байт; listens=" + (if (stats.exists()) Regex("\"videoId\"").findAll(stats.readText()).count() else 0) + "; counted=" + (if (stats.exists()) Regex("\"counted\":true").findAll(stats.readText()).count() else 0))
    val waveFile = File(dataDir, "files/wave/profile.json")
    println("wave/profile.json: ${if (waveFile.exists()) waveFile.length() else -1} байт")
    // перезапуск: очередь и позиция восстановлены, автовоспроизведения нет
    val c2 = AppContainer()
    val p2 = c2.registry.get<PlayerController>()
    until(10_000) { p2.state.value.queue.isNotEmpty() }
    val r = p2.state.value
    println("после перезапуска: очередь=${r.queue.size}, текущий=«${r.current?.title?.take(28)}», позиция=${r.positionMs / 1000} с, играет=${r.isPlaying}")
    c2.close()
    exitProcess(if (hangs == 0 && played >= target) 0 else 3)
}

private suspend fun restoreCheck(dataDir: File) {
    val c2 = AppContainer()
    val p2 = c2.registry.get<PlayerController>()
    val t0 = System.currentTimeMillis()
    while (System.currentTimeMillis() - t0 < 10_000 && p2.state.value.queue.isEmpty()) delay(100)
    delay(1_500)
    val r = p2.state.value
    println("после перезапуска: очередь=${r.queue.size}, текущий=«${r.current?.title?.take(28)}», позиция=${r.positionMs / 1000} с, играет=${r.isPlaying}, источник=${r.source}")
    c2.close()
    exitProcess(0)
}
