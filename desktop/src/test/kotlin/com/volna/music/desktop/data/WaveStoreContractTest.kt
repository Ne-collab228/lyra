package com.volna.music.desktop.data

import com.volna.music.domain.model.Track
import com.volna.music.wave.core.TagEntry
import com.volna.music.wave.core.TrackMeta
import com.volna.music.wave.core.TrackState
import com.volna.music.wave.core.ProfileDelta
import com.volna.music.wave.store.InMemoryWaveStore
import com.volna.music.wave.store.WaveStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Поведение [FileWaveStore] совпадает с контрактом [WaveStore], который реализуют RoomWaveStore (SQL в WaveDao) и InMemoryWaveStore:
 * радио от старых к новым (по fetchedAt, затем по id затравки), не больше maxRank первых треков в списке, список затравки заменяется
 * целиком, метаданные треков из радио не выбрасываются.
 */
class WaveStoreContractTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun meta(id: String, at: Long = 1_000L) = TrackMeta(Track(videoId = id, title = "t$id"), "ak$id", "A$id", null, "n$id", null, listOf(TagEntry("mood:x", "KEYWORD", 0.5f)), false, false, at)

    private fun stores(): List<Pair<String, WaveStore>> = listOf("memory" to InMemoryWaveStore(), "file" to FileWaveStore(File(tmp.newFolder(), "w.json"), {}, saveDelayMs = 60_000))

    private fun radio(s: WaveStore) = runBlocking {
        s.saveRadioEdges(mapOf("like:b" to (0 until 100).map { "b$it" }), 300)
        s.saveRadioEdges(mapOf("like:a" to listOf("a1", "a2", "a3")), 100)
        s.saveRadioEdges(mapOf("done:c" to listOf("c1", "c2")), 200)
        s.saveRadioEdges(mapOf("like:a" to listOf("a9", "a8")), 400) // заменяет список и переносит его в конец
    }

    @Test fun loadRadioListsIsOrderedByLoadTimeAndLimitedByRank() {
        for ((name, s) in stores()) {
            radio(s)
            val all = runBlocking { s.loadRadioLists(0, 60) }
            assertEquals(name, listOf("done:c", "like:b", "like:a"), all.map { it.first })
            assertEquals(name, 60, all[1].second.size)
            assertEquals(name, "b0", all[1].second.first()); assertEquals(name, "b59", all[1].second.last())
            assertEquals(name, listOf("a9", "a8"), all[2].second)
            assertEquals(name, listOf("like:b", "like:a"), runBlocking { s.loadRadioLists(250, 5) }.map { it.first })
            assertEquals(name, 5, runBlocking { s.loadRadioLists(250, 5) }[0].second.size)
            // полный список по-прежнему доступен через loadRadioEdges
            assertEquals(name, 100, runBlocking { s.loadRadioEdges(0) }["like:b"]!!.size)
            runBlocking { s.pruneRadioEdges(300) }
            assertEquals(name, listOf("like:b", "like:a"), runBlocking { s.loadRadioLists(0, 60) }.map { it.first })
        }
    }

    @Test fun equalLoadTimeIsOrderedBySeedIdLikeRoomQuery() {
        // Room: ORDER BY fetchedAt, seedId, rank
        val s = FileWaveStore(File(tmp.newFolder(), "w.json"), {}, saveDelayMs = 60_000)
        runBlocking {
            s.saveRadioEdges(mapOf("z:1" to listOf("z"), "b:1" to listOf("b"), "m:1" to listOf("m")), 500)
        }
        assertEquals(listOf("b:1", "m:1", "z:1"), runBlocking { s.loadRadioLists(0, 10) }.map { it.first })
        s.close()
    }

    @Test fun metadataOfRadioTracksSurvivesPruningAndTheSizeLimit() {
        val f = File(tmp.newFolder(), "w.json")
        FileWaveStore(f, {}, saveDelayMs = 60_000, maxMetas = 50).use { s ->
            runBlocking {
                s.saveRadioEdges(mapOf("like:s" to (0 until 40).map { "r$it" }), 5_000)
                s.saveMetas((0 until 40).map { meta("r$it", 100) })
                s.saveMetas((0 until 200).map { meta("junk$it", 100) })          // сверх лимита: уходят лишние, не радио
                s.saveProfileDelta(ProfileDelta(emptyMap(), emptyMap(), mapOf("stat1" to TrackState("n", 1, 0, 0, false, null, false)), emptyMap(), emptySet()))
                s.saveMetas(listOf(meta("stat1", 100)))
                s.pruneCandidates(10_000)                                          // всё старое и ничьё — мусор
            }
            val loaded = runBlocking { s.loadMetas((0 until 40).map { "r$it" } + "stat1" + (0 until 200).map { "junk$it" }) }
            assertTrue("радио сохранены", (0 until 40).all { "r$it" in loaded })
            assertTrue("со статистикой сохранён", "stat1" in loaded)
            assertTrue("мусор удалён", loaded.keys.none { it.startsWith("junk") })
            s.flush()
        }
        // после перезапуска метаданные радио читаются сразу
        FileWaveStore(f, {}).use { s -> assertEquals(40, runBlocking { s.loadMetas((0 until 40).map { "r$it" }) }.size) }
    }

    @Test fun fileFromTheEarlierBuildStillLoads() {
        val f = File(tmp.newFolder(), "w.json")
        // формат до 0.2.8: без новых полей и с радио в прежнем виде
        f.writeText("""{"cells":[{"key":"c","bucket":1,"pos":1.0,"neg":0.0,"strongNeg":0.0,"lastUpdated":5,"events":2,"evStamp":1}],
            "artists":[{"id":"a","name":"N","plays":3,"likedTracks":1,"dislikeCount":0,"libraryImported":false}],
            "edges":[{"seed":"like:x","at":900,"ids":["p","q"]}],
            "metas":[{"track":{"videoId":"p","title":"P"},"artistKey":"k","artistName":"K","normKey":"p","tags":[],"isRemix":false,"isLive":false,"fetchedAt":1}],
            "kv":{"a":"b"}}""")
        FileWaveStore(f, { fail("не должно быть сообщений: $it") }).use { s ->
            assertEquals(listOf("like:x" to listOf("p", "q")), runBlocking { s.loadRadioLists(0, 60) })
            assertNotNull(runBlocking { s.loadMetas(listOf("p")) }["p"])
            assertEquals(3, runBlocking { s.loadProfile() }.artists["a"]!!.plays)
        }
        assertTrue(f.parentFile.list()!!.none { it.contains("corrupt") })
    }

    @Test fun largeIndexStartsFastAndFileStaysReasonable() {
        val f = File(tmp.newFolder(), "w.json")
        val n = 150
        FileWaveStore(f, {}, saveDelayMs = 60_000).use { s ->
            runBlocking {
                for (i in 0 until n) s.saveRadioEdges(mapOf("like:seed$i" to (0 until 100).map { "t${i}_$it" }), 1_000L + i)
                s.saveMetas((0 until n).flatMap { i -> (0 until 100).map { meta("t${i}_$it") } })
            }
            val t0 = System.nanoTime(); s.flush(); val flushMs = (System.nanoTime() - t0) / 1_000_000
            println("ИНДЕКС: ${n} радио x 100, файл ${f.length() / 1024} КБ, запись ${flushMs} мс")
            assertTrue("запись $flushMs мс", flushMs < 3_000)
            assertTrue("размер ${f.length()}", f.length() < 30_000_000)
        }
        val t1 = System.nanoTime()
        FileWaveStore(f, {}).use { s ->
            val lists = runBlocking { s.loadRadioLists(0, 60) }
            val metas = runBlocking { s.loadMetas(lists.flatMap { it.second }) }
            val ms = (System.nanoTime() - t1) / 1_000_000
            println("ИНДЕКС: старт ${ms} мс, списков ${lists.size}, метаданных ${metas.size}")
            assertEquals(n, lists.size); assertEquals(n * 60, metas.size)
            assertTrue("старт $ms мс", ms < 3_000)
        }
    }

    @Test fun diagnosticsReportIsBuiltFromTheSharedSnapshot() {
        val d = com.volna.music.wave.WaveDiagnostics()
        d.recordServed(listOf(com.volna.music.wave.WaveServedTrack("v", "Название", "Артист", "лайк: X", radios = 2, artistRadios = 3)))
        d.recordRefill(1L, listOf(com.volna.music.wave.WaveSourceStat("радио", "g", 12, ms = 40)), 30, 4)
        val text = d.snapshot.value.reportText()
        assertTrue(text.contains("Название — Артист")); assertTrue(text.contains("пул 30"))
    }
}
