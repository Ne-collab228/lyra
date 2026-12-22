package com.volna.music.desktop.data

import com.volna.music.data.stats.ArtistSeenEntity
import com.volna.music.data.stats.FileStatsDao
import com.volna.music.data.stats.ListenEntity
import com.volna.music.data.stats.WaveEventEntity
import com.volna.music.desktop.di.DesktopPrefs
import com.volna.music.domain.model.Track
import com.volna.music.wave.core.ArtistState
import com.volna.music.wave.core.Cell
import com.volna.music.wave.core.CellKey
import com.volna.music.wave.core.ProfileDelta
import com.volna.music.wave.core.TagEntry
import com.volna.music.wave.core.TrackMeta
import com.volna.music.wave.core.TrackState
import com.volna.music.wave.store.SessionSnapshot
import com.volna.music.wave.store.StoredEvent
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DataFilesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val logs = ArrayList<String>()
    private val log: (String) -> Unit = { logs += it }

    private fun listen(id: String, played: Long = 40_000, source: String = "WAVE") = ListenEntity(
        id, "v$id", "T$id", "[]", null, null, 200_000, null, 1_000L + id.hashCode().mod(1000), played, source, false, "COMPLETED", true, "", true,
    )

    // ───────── SafeFiles ─────────

    @Test fun atomicWriteReplacesWholeFileAndLeavesNoTemp() {
        val f = File(tmp.root, "a/b.json")
        SafeFiles.writeAtomic(f, "one")
        SafeFiles.writeAtomic(f, "two-two")
        assertEquals("two-two", f.readText())
        assertEquals(listOf("b.json"), f.parentFile.list()!!.toList())
    }

    @Test fun corruptFileIsSetAsideWithLogAndReadReturnsNull() {
        val f = File(tmp.root, "data.json").apply { writeText("{ not json") }
        val r = SafeFiles.readParsed(f, log) { kotlinx.serialization.json.Json.parseToJsonElement(it) }
        assertNull(r)
        assertFalse(f.exists())
        assertTrue(tmp.root.list()!!.any { it.startsWith("data.json.corrupt-") })
        assertTrue(logs.single().contains("повреждён"))
        // следующий запуск начинает с чистого листа и не ругается
        assertNull(SafeFiles.readParsed(f, log) { it })
    }

    // ───────── статистика ─────────

    @Test fun statsSurviveRestartAndFlushOnClose() = runBlocking {
        val f = File(tmp.root, "stats.json")
        FileStatsDao(f, log, saveDelayMs = 60_000).use { dao ->
            dao.upsertListen(listen("1")); dao.upsertListen(listen("2", 10_000, "OTHER"))
            dao.insertWaveEvent(WaveEventEntity(at = 5, type = "LIKE", videoId = "v1", artistKey = null))
            assertEquals(1L, dao.markArtistSeen(ArtistSeenEntity("a", "A", 1, true)))
            assertEquals(-1L, dao.markArtistSeen(ArtistSeenEntity("a", "A", 2, true)))
        } // close() дописывает отложенные изменения
        FileStatsDao(f, log).use { dao ->
            assertEquals(2, dao.allListens().size)
            assertEquals(1, dao.waveListens("v1"))
            assertEquals(1, dao.allWaveEvents().size)
            assertEquals(-1L, dao.markArtistSeen(ArtistSeenEntity("a", "A", 3, true)))
            dao.upsertListen(listen("1", played = 90_000)) // тот же id — обновление, не дубль
            assertEquals(2, dao.allListens().size)
            assertEquals(90_000, dao.allListens().first { it.id == "1" }.playedMs)
        }
        assertTrue(logs.isEmpty())
    }

    @Test fun statsDebouncedWriteHappensInBackground() = runBlocking {
        val f = File(tmp.root, "stats.json")
        val dao = FileStatsDao(f, log, saveDelayMs = 50)
        dao.upsertListen(listen("1"))
        val end = System.currentTimeMillis() + 3000
        while (!f.exists() && System.currentTimeMillis() < end) Thread.sleep(20)
        assertTrue("файл статистики не записан в фоне", f.exists())
        dao.close()
    }

    @Test fun damagedStatsFileIsSetAsideAndAppStartsEmpty() = runBlocking {
        val f = File(tmp.root, "stats.json").apply { writeText("\u0000\u0000garbage") }
        FileStatsDao(f, log).use { dao ->
            assertEquals(0, dao.allListens().size)
            dao.upsertListen(listen("1"))
        }
        assertTrue(tmp.root.list()!!.any { it.startsWith("stats.json.corrupt-") })
        assertTrue(logs.any { it.contains("stats.json") })
        FileStatsDao(f, log).use { assertEquals(1, runBlocking { it.allListens().size }) }
    }

    // ───────── профиль волны ─────────

    private fun meta(id: String) = TrackMeta(
        Track(videoId = id, title = "t$id"), "ak$id", "Artist $id", "alb", "norm$id", 2020,
        listOf(TagEntry("mood:calm", "KEYWORD", 0.7f)), false, true, 123L,
    )

    @Test fun waveProfileSurvivesRestart() = runBlocking {
        val f = File(tmp.root, "wave/profile.json")
        FileWaveStore(f, log, saveDelayMs = 60_000).use { s ->
            s.saveProfileDelta(
                ProfileDelta(
                    cells = mapOf(CellKey("a:x", 3) to Cell(1.5, 0.5, 0.0, 99L, 4, 7)),
                    artists = mapOf("x" to ArtistState("X", 3, 1, 0, null, 5L, true)),
                    tracks = mapOf("v1" to TrackState("k", 2, 1, 1, true, 8L, false)),
                    bans = mapOf("a:bad" to null, "t:tmp" to 1000L),
                ),
            )
            s.appendEvent(StoredEvent("v1", "x", 10, 20_000, 200_000, "SKIP", "sess", "WAVE", 1, 2, 3))
            s.saveMetas(listOf(meta("v1")))
            s.setKv("liked", "a,b")
            s.saveRadioEdges(mapOf("seed" to listOf("a", "b")), 50L)
            s.saveSession(SessionSnapshot("s", 1, "WORK", null, null, null, "track", "v1", mapOf("mood:calm" to 0.2f), mapOf("x" to 2), 1, 0.4f, mapOf("src" to 1.1), listOf("q1")))
        }
        FileWaveStore(f, log).use { s ->
            val p = s.loadProfile()
            assertEquals(Cell(1.5, 0.5, 0.0, 99L, 4, 7), p.cells[CellKey("a:x", 3)])
            assertEquals("X", p.artists["x"]?.name)
            assertTrue(p.tracks["v1"]!!.liked)
            assertEquals(setOf("a:bad", "t:tmp"), p.bans.keys)
            assertNull(p.bans["a:bad"])
            assertEquals("a,b", s.getKv("liked"))
            assertEquals(listOf("a", "b"), s.loadRadioEdges(0)["seed"])
            val m = s.loadMetas(listOf("v1", "zzz"))
            assertEquals(setOf("v1"), m.keys)
            assertEquals("Artist v1", m["v1"]!!.artistName)
            assertEquals(0.7f, m["v1"]!!.tagEntries.single().weight, 0f)
            s.clearProfile()
            assertTrue(s.loadProfile().cells.isEmpty())
        }
        FileWaveStore(f, log).use { assertTrue(runBlocking { it.loadProfile().artists.isEmpty() }) }
        assertTrue(logs.isEmpty())
    }

    @Test fun damagedWaveFileIsSetAsideAndStartIsClean() = runBlocking {
        val f = File(tmp.root, "profile.json").apply { writeText("{\"cells\": [ {") }
        FileWaveStore(f, log).use { s -> assertTrue(s.loadProfile().cells.isEmpty()); s.setKv("k", "v") }
        assertTrue(tmp.root.list()!!.any { it.startsWith("profile.json.corrupt-") })
        FileWaveStore(f, log).use { assertEquals("v", runBlocking { it.getKv("k") }) }
    }

    // ───────── настройки desktop ─────────

    @Test fun prefsPersistVolumeAndShareState() {
        DesktopPrefs.resetForTests()
        val ctx = android.content.Context(tmp.root)
        DesktopPrefs(ctx).apply { volumePercent = 35; normalize = false; output = "Speakers" }
        assertEquals(35, DesktopPrefs(ctx).volumePercent) // другой экземпляр видит то же
        DesktopPrefs.flushAll()
        DesktopPrefs.resetForTests()
        val again = DesktopPrefs(ctx)
        assertEquals(35, again.volumePercent); assertFalse(again.normalize); assertEquals("Speakers", again.output)
    }

    @Test fun damagedPrefsFallBackToDefaults() {
        DesktopPrefs.resetForTests()
        File(tmp.root, "desktop-prefs.json").writeText("%%%")
        val p = DesktopPrefs(android.content.Context(tmp.root))
        assertEquals(100, p.volumePercent); assertTrue(p.normalize)
        assertTrue(tmp.root.list()!!.any { it.startsWith("desktop-prefs.json.corrupt-") })
    }

    // ───────── устойчивость форматов и параллельная запись ─────────

    @Test fun parallelWritersToOneFileNeverCorruptItOrLeaveTemps() {
        val f = File(tmp.root, "shared.json")
        val errors = java.util.concurrent.atomic.AtomicInteger()
        val threads = (1..8).map { n ->
            Thread { repeat(60) { i -> try { SafeFiles.writeAtomic(f, "{\"w\":$n,\"i\":$i,\"pad\":\"${"x".repeat(2000)}\"}") } catch (e: Exception) { errors.incrementAndGet() } } }
        }
        threads.forEach { it.start() }
        // читатель всегда видит целый JSON
        var bad = 0
        while (threads.any { it.isAlive }) { if (f.exists()) { val t = runCatching { f.readText() }.getOrNull(); if (t != null && !t.endsWith("}")) bad++ } }
        threads.forEach { it.join() }
        assertEquals(0, errors.get()); assertEquals(0, bad)
        assertEquals(emptyList<String>(), tmp.root.list()!!.filter { it.endsWith(".tmp") })
    }

    @Test fun statsFileFromAnotherVersionIsNotQuarantined() {
        val f = File(tmp.root, "stats.json")
        f.writeText("""{"formatVersion":7,"future":{"a":1},"listens":[
            {"id":"x1","videoId":"v1","title":"Новое","startedAt":5,"playedMs":31000,"counted":true,"newField":[1,2],"outcome":"COMPLETED"},
            {"id":"broken","startedAt":"не число"},
            {"id":"old1"}],
            "waveEvents":[{"at":1,"type":"SKIP","videoId":"v1","extra":true}],"artistsSeen":[{"artistKey":"k","name":"N"}]}""")
        FileStatsDao(f, log).use { d ->
            val all = runBlocking { d.allListens() }
            assertEquals(listOf("old1", "x1"), all.map { it.id }.sorted())
            assertEquals(31000L, all.first { it.id == "x1" }.playedMs)
            assertEquals(1, runBlocking { d.allWaveEvents() }.size)
        }
        assertTrue(logs.none { it.contains("повреждён") })
        assertTrue(f.parentFile.list()!!.none { it.contains("corrupt") })
    }

    @Test fun statsFileIsRewrittenLessOftenAsItGrows() {
        val f = File(tmp.root, "stats.json")
        FileStatsDao(f, log, saveDelayMs = 50).use { d ->
            runBlocking { repeat(2000) { d.upsertListen(listen("g$it")) } }
            d.flush()
            assertTrue("размер ${f.length()}", f.length() > 200_000)
            val before = f.lastModified()
            runBlocking { d.upsertListen(listen("late")) }
            Thread.sleep(400) // при маленьком файле записали бы уже через 50 мс; большой ждёт дольше
            assertEquals("большой файл не переписывается каждые 50 мс", before, f.lastModified())
        }
        FileStatsDao(f, log).use { assertEquals(2001, runBlocking { it.allListens() }.size) } // close() записал всё
    }

    @Test fun waveFileWithUnknownAndMissingFieldsKeepsTheRestOfTheProfile() {
        val f = File(tmp.root, "wave.json")
        f.writeText("""{"futureThing":1,"kv":{"k":"v"},
            "cells":[{"key":"c","bucket":2,"pos":1.5,"extra":"?"},{"bucket":"плохой"}],
            "artists":[{"id":"a","name":"Имя"}],"events":[{"v":"vid","at":9,"t":"SKIP","s":"s1","src":"WAVE"}],
            "metas":[{"artistKey":"x"}]}""")
        FileWaveStore(f, log).use { s ->
            val p = runBlocking { s.loadProfile() }
            assertEquals(1, p.cells.size); assertEquals(1.5, p.cells[CellKey("c", 2)]!!.pos, 0.0)
            assertEquals("Имя", p.artists["a"]!!.name)
            assertEquals("v", runBlocking { s.getKv("k") })
        }
        assertTrue(f.parentFile.list()!!.none { it.contains("corrupt") })
    }
}
