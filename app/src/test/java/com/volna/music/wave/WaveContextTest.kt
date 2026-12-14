package com.volna.music.wave

import com.volna.music.domain.*
import com.volna.music.domain.model.*
import com.volna.music.wave.core.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.Locale
import kotlin.random.Random

private fun mkTrack(id: String, title: String, artist: String) =
    Track(id, title, listOf(ArtistRef("UC_$artist", artist)), AlbumRef("AL_$id", "Album $id"), durationMs = 200_000L)

/** Проверка близости к контексту сессии: «Волна несёт чушь» (после бразильского фонка — Last Christmas из чартов). */
class ContextClosenessUnitTest {
    private val cfg = WaveConfig()
    private val t0 = 1_800_000_000_000L

    private fun cand(id: String, title: String, artist: String, src: CandSource, seeds: String? = null): Candidate =
        Candidate(TagHeuristics.build(mkTrack(id, title, artist), cfg, t0), src, seeds, t0, 0.9f)

    /** Профиль «зрелый» (≥ matureEvents оценок) вокруг артиста Loved. */
    private fun matureProfile(): WaveProfile {
        val p = WaveProfile(cfg)
        repeat(200) { i ->
            val m = TagHeuristics.build(mkTrack("l$i", "Loved Song $i", "Loved"), cfg, t0)
            p.applyWeight(m.artistKey, m.videoId, m.tags, 1.0, t0, 0)
            p.registerEvent(0, t0)
            p.updateArtist(m.artistKey, m.artistName) { it.copy(plays = it.plays + 1) }
            p.updateTrack(m.videoId, m.normKey) { it.copy(plays = it.plays + 1) }
        }
        return p
    }

    private fun scorer(profile: WaveProfile, session: WaveSession, graph: RadioGraph? = null, settings: WaveSettings = WaveSettings()): Scorer {
        session.settings = settings
        return Scorer(cfg, profile, session, WaveParams.resolve(cfg, session, profile), t0, 0, graph)
    }

    private fun session() = WaveSession("s", WaveSeed.MyWave, WaveSettings(), t0)

    @Test fun seasonalKeywordsAreTaggedButNotSantana() {
        fun seasonal(title: String) = (TagHeuristics.build(mkTrack("x", title, "A"), cfg, t0).tags[Tags.SEASONAL] ?: 0f) >= 0.5f
        assertTrue(seasonal("Last Christmas")); assertTrue(seasonal("Jingle Bells")); assertTrue(seasonal("Новогодняя ночь"))
        assertTrue(seasonal("Let It Snow! Let It Snow!")); assertTrue(seasonal("Santa Claus Is Coming to Town"))
        assertFalse(seasonal("Smooth")); assertFalse(seasonal("Santana Blues")); assertFalse(seasonal("Montagem Tropical"))
    }

    @Test fun coldStartAllowsCharts() {
        val p = WaveProfile(cfg)                                    // пустой профиль, в сессии ещё ничего не дослушано
        val sc = scorer(p, session())
        assertTrue(sc.contextStrength < cfg.alienMinStrength)
        assertFalse(sc.isAlien(cand("c1", "Sunny Afternoon", "Kinks", CandSource.CHART)))
        assertFalse(sc.isAlien(cand("c2", "Last Christmas", "Wham", CandSource.CHART)))   // слабый контекст: сезонное допустимо
    }

    @Test fun strongContextRejectsUnrelatedChartHomeNewAndMood() {
        val sc = scorer(matureProfile(), session())
        assertTrue(sc.contextStrength >= cfg.alienMinStrength)
        for (src in listOf(CandSource.CHART, CandSource.HOME, CandSource.NEW, CandSource.MOOD)) {
            assertTrue("$src", sc.isAlien(cand("c_$src", "Sunny Afternoon", "Kinks", src)))
        }
        // радио/библиотека/«похожее» привязаны к контексту сами — не отсекаются этим фильтром
        for (src in listOf(CandSource.R_TRK, CandSource.R_ART, CandSource.SIM_ART, CandSource.LIB)) {
            assertFalse("$src", sc.isAlien(cand("r_$src", "Sunny Afternoon", "Kinks", src)))
        }
    }

    @Test fun chartTrackOfFamiliarArtistOrRadioNeighbourIsNotAlien() {
        val p = matureProfile()
        val graph = RadioGraph(cfg)
        val s = session()
        val own = cand("c1", "Another Hit", "Loved", CandSource.CHART)                  // артист из профиля
        val neighbour = cand("c2", "Neighbour Hit", "Friend", CandSource.CHART)         // в радио любимого трека
        val stranger = cand("c3", "Stranger Hit", "Stranger", CandSource.CHART)
        graph.put("l199", listOf("zz1", "zz2", neighbour.videoId, "zz3"), t0)   // радио недавно оценённого трека
        val sc = scorer(p, s, graph)
        assertFalse("own ${sc.closeness(own)}", sc.isAlien(own)); assertFalse("neighbour ${sc.closeness(neighbour)} graph=${sc.graphScore(neighbour.videoId)}", sc.isAlien(neighbour)); assertTrue(sc.isAlien(stranger))
        assertTrue(sc.closeness(neighbour) > sc.closeness(stranger))
        // штраф мягкий и падает по мере близости
        assertTrue(sc.breakdown(stranger).penalty > sc.breakdown(neighbour).penalty)
    }

    @Test fun artistNeighbourhoodInRadioMakesChartTrackClose() {
        val p = matureProfile()
        val graph = RadioGraph(cfg)
        val loved = cand("l199", "Loved Song 199", "Loved", CandSource.LIB)
        val peer = cand("p1", "Peer Hit", "Peer", CandSource.CHART)
        val artistOf = mapOf(loved.videoId to loved.meta.artistKey, peer.videoId to peer.meta.artistKey, "z1" to "UC_Z", "z2" to "UC_Z2")
        graph.artistOf = { artistOf[it] }
        // в радио другого трека артисты Loved и Peer идут рядом → «артистное соседство»
        graph.put("z1", listOf(loved.videoId, peer.videoId, "z2"), t0)
        val sc = scorer(p, session(), graph)
        assertFalse("closeness=${sc.closeness(peer)} strength=${sc.contextStrength}", sc.isAlien(peer))
    }

    @Test fun seasonalIsAlienInStrongContextUnlessSeasonalWasListened() {
        val p = matureProfile()
        val s = session()
        val xmas = cand("x1", "Last Christmas", "Wham", CandSource.R_TRK)          // даже из радио: сезонное вне сезона
        assertTrue(scorer(p, s).isAlien(xmas))
        // пользователь в этой сессии дослушал рождественский трек — сезонное допустимо
        val played = cand("x0", "Jingle Bells", "Choir", CandSource.R_TRK)
        s.sequence += SeqItem(played.meta, SlotClass.NOVEL, true, null, CandSource.R_TRK, Outcome.COMPLETED)
        assertFalse(scorer(p, s).isAlien(xmas))
    }

    @Test fun popularCharacterAndExplicitMoodBypassTheFilter() {
        val p = matureProfile()
        val chart = cand("c1", "Sunny Afternoon", "Kinks", CandSource.CHART)
        assertFalse(scorer(p, session(), settings = WaveSettings(character = WaveCharacter.POPULAR)).isAlien(chart))
        assertFalse(scorer(p, session(), settings = WaveSettings(mood = WaveMood.CALM)).isAlien(chart))
        assertFalse(scorer(p, session(), settings = WaveSettings(activity = WaveActivity.WORK)).isAlien(chart))
        assertTrue(scorer(p, session()).isAlien(chart))
    }

    @Test fun rejectedContextStepsAsideForExplorationButNotForSeasonal() {
        val p = matureProfile()
        val s = session()
        repeat(4) { i -> s.sequence += SeqItem(TagHeuristics.build(mkTrack("k$i", "K$i", "Old$i"), cfg, t0), SlotClass.FAMILIAR, false, null, null, Outcome.SKIPPED) }
        val sc = scorer(p, s)
        // пользователь пропускает то, что мы считали его вкусом: ищем новое — чарты/новинки допустимы
        assertTrue(sc.contextStrength < cfg.alienMinStrength)
        assertFalse(sc.isAlien(cand("c1", "Sunny Afternoon", "Kinks", CandSource.CHART)))
        // но рождественская классика всё равно не нужна
        assertTrue(sc.isAlien(cand("c2", "Last Christmas", "Wham", CandSource.CHART)))
    }

    @Test fun contextStrengthGrowsWithCompletedTracksAndSeed() {
        val p = WaveProfile(cfg)
        val s = session()
        assertEquals(0.0, scorer(p, s).contextStrength, 1e-9)
        repeat(3) { i -> s.sequence += SeqItem(TagHeuristics.build(mkTrack("a$i", "A$i", "X$i"), cfg, t0), SlotClass.NOVEL, true, null, null, Outcome.COMPLETED) }
        assertEquals(1.0, scorer(p, s).contextStrength, 1e-9)
        val seeded = WaveSession("s2", WaveSeed.ByTrack(mkTrack("s", "Seed", "Seeder")), WaveSettings(), t0)
        assertTrue(scorer(p, seeded).contextStrength >= cfg.ctxSeedStrength)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ContextEngineTest {
    private val catalog = Catalog(perGenre = 10, tracksPerArtist = 20)
    private val xmas = listOf(
        mkTrack("xmas1", "Last Christmas", "Wham"), mkTrack("xmas2", "All I Want for Christmas Is You", "Carey"),
        mkTrack("xmas3", "Jingle Bell Rock", "Helms"),
    )
    private val alienHit = mkTrack("alien1", "Sunny Afternoon", "Kinks")
    private val extras = xmas + alienHit
    private val extraIds = extras.map { it.videoId }.toSet()

    /**
     * Играет [n] треков: у пользователя сложившийся вкус (залогинен, импортировано ≈200 лайков в жанре [genre] — контекст сильный с первого
     * трека, как у человека, который слушал «Montagem»); он дослушивает/лайкает любимое, остальное и чужие чарт-треки пропускает.
     */
    private fun run(seed: Int, n: Int, settings: WaveSettings, genre: String = "electronic"): List<Track> {
        val out = ArrayList<Track>()
        runTest {
            val likes = catalog.tracks.filter { it.artist.genre == genre }.shuffled(Random(seed)).take(200).map { it.track.videoId }
            val rig = Rig(backgroundScope, testScheduler, catalog, seed = seed, likedIds = likes)
            rig.music.homeWorks = true
            rig.music.extraChartTracks = extras
            val fav = catalog.artists.filter { it.genre == genre }.take(2).map { it.id }.toSet()
            val user = SyntheticUser(catalog, seed * 10, setOf(genre), fav, null)
            rig.engine.importFromAccount(); rig.settle()
            rig.engine.start(WaveSeed.MyWave, settings)
            repeat(n) {
                val t = rig.engine.next(1).firstOrNull() ?: return@repeat
                out += t
                if (t.videoId in extraIds) { rig.started(t); rig.skipped(t, 4_000) } else user.react(rig, t)
            }
        }
        return out
    }

    @Test fun phonkSessionNeverGetsChristmasOrAlienChartHits() {
        val played = (1..6).map { run(it, 60, WaveSettings()) }
        val seasonal = played.flatMapIndexed { i, l -> l.filter { it.videoId in xmas.map { x -> x.videoId } }.map { "run${i + 1}:${it.title}" } }
        val alien = played.sumOf { l -> l.count { it.videoId == alienHit.videoId } }
        println("CONTEXT default: seasonal played = $seasonal, alien chart hit played = $alien of ${played.sumOf { it.size }}")
        assertTrue("рождественское после фонка в волне: $seasonal", seasonal.isEmpty())
        // несезонный чужой хит — по-прежнему не должен проходить; единичный случай допускается: когда пользователь пропускает всё подряд,
        // контекст «не работает» и волна нарочно ищет новое (чарты допустимы)
        assertTrue("чужой хит из чартов проходит слишком часто: $alien", alien <= 1)
        // и это не потому, что чарт-треки вообще не доходят до пула: в «Популярном» (контекст не фильтруется) те же треки играют
        val popular = (1..6).map { run(it, 60, WaveSettings(character = WaveCharacter.POPULAR)) }
        val shown = popular.sumOf { l -> l.count { it.videoId in extraIds } }
        println("CONTEXT popular: extras played = $shown")
        assertTrue("в «Популярном» чартовые хиты должны играть: $shown", shown >= 1)
    }

    @Test fun threeEarlySkipsOfAStyleMakeTheWaveLeaveIt() {
        val before = ArrayList<Double>(); val after = ArrayList<Double>()
        for (seed in 1..6) runTest {
            val rig = Rig(backgroundScope, testScheduler, catalog, seed = seed)
            rig.engine.start(WaveSeed.MyWave, WaveSettings())
            val user = SyntheticUser(catalog, seed * 10, setOf("rock", "pop"), emptySet(), null)
            fun genre(t: Track) = catalog.byId.getValue(t.videoId).artist.genre
            val head = ArrayList<Track>()
            repeat(20) { val t = rig.engine.next(1).first(); head += t; rig.started(t); rig.completed(t) }     // всё дослушивается: вкус «всеядный»
            // доминирующий жанр головы; дальше пользователь рубит его ранними пропусками, остальное дослушивает
            val g = head.groupingBy(::genre).eachCount().maxByOrNull { it.value }!!.key
            var skipped = 0
            val tail = ArrayList<Track>()
            repeat(25) {
                val t = rig.engine.next(1).first(); rig.started(t)
                if (genre(t) == g) { rig.skipped(t, 3_500); skipped++ } else { rig.completed(t) }
                if (skipped > 3) tail += t
            }
            before += head.count { genre(it) == g } / head.size.toDouble()
            after += tail.count { genre(it) == g } / tail.size.coerceAtLeast(1).toDouble()
        }
        println("STYLE leave: before=${before.map { f(it) }} after(after 3 skips)=${after.map { f(it) }}")
        assertTrue("после 3 ранних пропусков стиль уходит: ${f(before.average())} → ${f(after.average())}", after.average() <= before.average() * 0.5 && after.average() <= 0.20)
    }

    @Test fun sessionStyleFadesBetweenSessionsAndSurvivesRestart() = runTest {
        val store = com.volna.music.wave.store.InMemoryWaveStore()
        val rig = Rig(backgroundScope, testScheduler, catalog, store = store)
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        repeat(6) { val t = rig.engine.next(1).first(); rig.started(t); rig.skipped(t, 3_500) }
        val before = rig.engine.sessionForTest!!.taste.artistWeights().toMap()
        assertTrue("сессионная модель что-то выучила", before.isNotEmpty() && before.values.any { it < -0.5 })
        rig.engine.stop(); rig.settle()
        // новая сессия того же движка: часть весов переносится, остальное забыто
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        val carried = rig.engine.sessionForTest!!.taste.artistWeights().toMap()
        val k = before.entries.first { carried.containsKey(it.key) }
        assertEquals(k.value * WaveConfig().styleCarry, carried.getValue(k.key), 0.02)
        // перезапуск приложения: тот же стор — вес читается из хранилища
        rig.engine.stop(); rig.settle()
        val rig2 = Rig(backgroundScope, testScheduler, catalog, store = store)
        rig2.engine.start(WaveSeed.MyWave, WaveSettings())
        assertTrue("после перезапуска перенос из хранилища", rig2.engine.sessionForTest!!.taste.artistWeights().isNotEmpty())
    }

    private fun f(x: Double) = String.format(Locale.US, "%.0f%%", x * 100)
}

/** Старт «Моей волны» при частично недоступной сети: ретрай/бэкофф, запись в диагностику, восстановление. */
@OptIn(ExperimentalCoroutinesApi::class)
class WaveStartResilienceTest {
    private val catalog = Catalog(perGenre = 10, tracksPerArtist = 20)
    private val likes = catalog.tracks.filter { it.artist.genre in setOf("rock", "pop") }.shuffled(Random(5)).take(300).map { it.track.videoId }

    @Test fun unfamiliarSourcesFailAtStartThenRecover() = runTest {
        val rig = Rig(backgroundScope, testScheduler, catalog, likedIds = likes)
        rig.music.failSources = setOf("radio", "artist", "related", "home", "moods", "browse", "playlist", "new", "album", "charts")
        rig.engine.importFromAccount(); rig.settle()
        val first = rig.engine.start(WaveSeed.MyWave, WaveSettings())
        rig.settle()
        // сеть незнакомого недоступна: старт не пустой (лайки допустимы как запасной вариант), но не вся очередь подряд — и отказ записан
        assertTrue("старт должен что-то отдать", first.isNotEmpty())
        val diag = rig.engine.diag.snapshot.value
        assertTrue("источники с ошибкой в диагностике: ${diag.sources.map { it.name + ":" + it.count }}", diag.sources.any { it.count < 0 && it.error != null })
        assertTrue("ошибки записаны", diag.errors.isNotEmpty())
        assertTrue("ретрай: больше одной попытки", diag.sources.any { it.attempts > 1 })
        // сеть вернулась, бэкофф (10 мин) прошёл — незнакомое появляется в потоке
        rig.music.failSources = emptySet()
        rig.advance(11 * 60_000L)
        rig.engine.next(1); rig.settle()
        rig.engine.awaitIdle()
        val liked = likes.toSet()
        val tail = (1..40).map { rig.engine.next(1).first() }
        val unfamiliar = tail.count { it.videoId !in liked }
        println("RESILIENCE after recovery: unfamiliar in next 40 = $unfamiliar")
        assertTrue("после восстановления сети в потоке ≥ 50% незнакомого: $unfamiliar/40", unfamiliar >= 20)
    }

    @Test fun networkSourcesAreRequestedInParallelAtStart() = runTest {
        val rig = Rig(backgroundScope, testScheduler, catalog, likedIds = likes)
        rig.engine.importFromAccount(); rig.settle()
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        rig.settle()
        // уже на старте ушли и радио по лайкам, и артисты, и чарты — не «когда кончится пул лайков»
        val c = rig.music.calls
        assertTrue("radio: ${c["radio"]}", (c["radio"] ?: 0) >= 1)
        assertTrue("artist: ${c["artist"]}", (c["artist"] ?: 0) >= 1)
        assertTrue("charts: ${c["charts"]}", (c["charts"] ?: 0) >= 1)
        val seq = rig.engine.sequenceForTest()
        assertTrue("в первых двух не больше одного лайка подряд", seq.take(2).count { it.liked } <= 1)
    }
}
