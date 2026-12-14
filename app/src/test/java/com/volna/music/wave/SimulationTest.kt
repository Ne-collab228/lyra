package com.volna.music.wave

import com.volna.music.domain.*
import com.volna.music.domain.model.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.Locale
import kotlin.math.ln
import kotlin.random.Random

/**
 * Синтетический пользователь со скрытыми предпочтениями в латентном пространстве каталога: «якоря» — центры любимых жанров
 * и векторы любимых артистов; приязнь к треку — гладкая функция косинусной близости к ближайшему якорю.
 * [seed] — зерно реакций (разное по прогонам), taste задаётся жанрами/артистами.
 */
class SyntheticUser(val catalog: Catalog, val seed: Int, var likedGenres: Set<String>, val favArtists: Set<String>, val ruLover: Boolean?) {
    private val rnd = Random(seed)

    private fun sig(x: Double) = 1.0 / (1.0 + kotlin.math.exp(-x))

    /** Вероятность, что пользователю понравится трек. */
    fun p(t: Catalog.CTrack): Double {
        var best = 0.07
        for (g in likedGenres) best = maxOf(best, 0.07 + 0.55 * sig((cosLatent(t.vec, catalog.genreCenter.getValue(g)) - 0.6) / 0.08))
        for (id in favArtists) best = maxOf(best, 0.07 + 0.85 * sig((cosLatent(t.vec, catalog.artistById.getValue(id).vec) - 0.9) / 0.03))
        val a = t.artist
        var p = best
        if (ruLover == true && !a.ru) p *= 0.6
        if (ruLover == false && a.ru) p *= 0.6
        return p.coerceIn(0.0, 0.97)
    }

    fun meanP() = catalog.tracks.map(::p).average()

    class Reaction(val hit: Boolean, val liked: Boolean, val disliked: Boolean)

    /** Реагирует: дослушивает/лайкает любимое, скипает нелюбимое. */
    suspend fun react(rig: Rig, t: Track): Reaction {
        val ct = catalog.byId.getValue(t.videoId)
        val p = p(ct)
        rig.started(t)
        return if (rnd.nextDouble() < p) {
            val like = rnd.nextDouble() < 0.3
            rig.completed(t)
            if (like) rig.liked(t)
            Reaction(true, like, false)
        } else {
            val early = rnd.nextDouble() < 0.5
            rig.skipped(t, if (early) 3_000L + rnd.nextInt(4_000) else 8_000L + rnd.nextInt(30_000))
            val dis = p < 0.1 && rnd.nextDouble() < 0.04
            if (dis) rig.disliked(t)
            Reaction(false, false, dis)
        }
    }
}

class SimResult(
    val hits: List<Boolean>, val artists: List<String>, val genres: List<String>,
    val likes: Int, val skips: Int, val newArtist: List<Boolean>, val minArtistGap: Int, val levels: List<Int>,
    val maxSkipStreak: Int, val meanP: Double, val playedP: List<Double>,
    /** Флаги «новое» и уровни ослабления ограничений, как их выставил движок. */
    val engineNew: List<Boolean> = emptyList(), val seqLevels: List<Int> = emptyList(), val seqClasses: List<String> = emptyList(),
)

@OptIn(ExperimentalCoroutinesApi::class)
private fun simulate(
    user: SyntheticUser, settings: WaveSettings, n: Int, favorites: List<Catalog.CArtist> = emptyList(),
    loggedIn: Boolean = true, driftAt: Int? = null, driftTo: Set<String> = emptySet(), baseline: Boolean = false,
    catalog: Catalog = user.catalog,
): SimResult {
    var result: SimResult? = null
    runTest {
        val rig = Rig(backgroundScope, testScheduler, catalog, loggedIn = loggedIn, seed = user.seed)
        if (favorites.isNotEmpty()) rig.engine.setFavoriteArtists(favorites.map { ArtistSummary(it.id, it.name) })
        val hits = ArrayList<Boolean>(); val artists = ArrayList<String>(); val genres = ArrayList<String>()
        val playedP = ArrayList<Double>(); val seen = HashSet<String>(); val newFlags = ArrayList<Boolean>()
        var likes = 0; var skips = 0; var streak = 0; var maxStreak = 0
        val rnd = Random(user.seed + 999)
        if (!baseline) rig.engine.start(WaveSeed.MyWave, settings)
        repeat(n) { i ->
            if (driftAt != null && i == driftAt) user.likedGenres = driftTo
            val t = if (baseline) catalog.tracks[rnd.nextInt(catalog.tracks.size)].track else rig.engine.next(1).firstOrNull() ?: return@repeat
            val ct = catalog.byId.getValue(t.videoId)
            val r = user.react(rig, t)
            hits += r.hit; if (r.liked) likes++
            if (r.hit) streak = 0 else { skips++; streak++; maxStreak = maxOf(maxStreak, streak) }
            artists += ct.artist.id; genres += ct.artist.genre; playedP += user.p(ct)
            newFlags += seen.add(ct.artist.id)
        }
        var gap = Int.MAX_VALUE; val last = HashMap<String, Int>()
        for ((i, a) in artists.withIndex()) { last[a]?.let { gap = minOf(gap, i - it) }; last[a] = i }
        val seq = if (baseline) emptyList() else rig.engine.sequenceForTest()
        result = SimResult(
            hits, artists, genres, likes, skips, newFlags, gap, if (baseline) emptyList() else rig.engine.levelCounts.toList(), maxStreak, user.meanP(), playedP,
            seq.map { it.isNew }, seq.map { it.level }, seq.map { it.cls?.name ?: "-" },
        )
    }
    return result!!
}

private fun entropy(items: List<String>): Double {
    val c = items.groupingBy { it }.eachCount().values.map { it.toDouble() / items.size }
    return -c.sumOf { it * ln(it) } / ln(2.0)
}

private fun rate(l: List<Boolean>) = l.count { it } / l.size.toDouble()
private fun pct(x: Double) = String.format(Locale.US, "%.0f%%", x * 100)
private fun pct1(x: Double) = String.format(Locale.US, "%.2f%%", x * 100)
private fun f2(x: Double) = String.format(Locale.US, "%.2f", x)

class SimulationTest {
    /** Реалистичный каталог: 80 артистов (10 на жанр) × 20–22 трека ≈ 1700 треков — к концу сессии он не исчерпывается (см. оракул в docs). */
    private val catalog = Catalog(perGenre = 10, tracksPerArtist = 20)
    private val bigCatalog = catalog
    /** WAVE_QUICK=1 — быстрый отладочный прогон (3 прогона, без экспериментов 2 и 4, без проверок). Приёмка — только полный. */
    private val quick = System.getenv("WAVE_QUICK") != null
    /** 6 вкусов × 24 прогона = 144 прогона с фиксированными зёрнами (зёрна — номера прогонов, не время). */
    private val runs = System.getenv("WAVE_RUNS")?.toInt() ?: 24
    private val pool = java.util.concurrent.Executors.newFixedThreadPool(3) { r -> Thread(r).apply { isDaemon = true } }
    /** Независимые прогоны симуляции идут параллельно (каждый — со своим движком, каталог только читается). */
    private fun <T> par(n: Int, f: (Int) -> T): List<T> = (0 until n).map { i -> pool.submit<T> { f(i) } }.map { it.get() }

    private class Taste(val seed: Int, val likedGenres: Set<String>, val favArtists: Set<String>, val ruLover: Boolean?)

    private fun tastes(cat: Catalog = catalog): List<Taste> = (1..6).map { s ->
        val r = Random(s * 31)
        val lg = cat.genres.shuffled(r).take(2).toSet()
        val fav = cat.artists.filter { it.genre in lg }.shuffled(r).take(3).map { it.id }.toSet()
        Taste(s, lg, fav, ruLover = when (s % 3) { 0 -> true; 1 -> null; else -> false })
    }

    /** Свежий пользователь для прогона [run]: разные зёрна реакций и движка. */
    private fun user(t: Taste, run: Int, cat: Catalog = catalog, favs: Boolean = true, genres: Set<String> = t.likedGenres) =
        SyntheticUser(cat, t.seed * 10 + run, genres, if (favs) t.favArtists else emptySet(), t.ruLover)

    /** Скользящее максимум числа «новых» (по определению движка) в окне из 20 треков, начиная с трека [from]. */
    private fun maxNewInWindow(r: SimResult, from: Int): Int {
        var best = 0
        for (i in from..(r.engineNew.size - 20)) {
            if (r.seqLevels.subList(i, i + 20).any { it >= 2 }) continue // окна с ослаблением ограничений не считаем (как в newTracksAreLimitedInDefaultMode)
            best = maxOf(best, r.engineNew.subList(i, i + 20).count { it })
        }
        return best
    }

    /** (окон с ослаблением, всего окон) из 20 треков, начиная с трека [from]. */
    private fun relaxedWindows(r: SimResult, from: Int): Pair<Int, Int> {
        var rel = 0; var tot = 0
        for (i in from..(r.seqLevels.size - 20)) { tot++; if (r.seqLevels.subList(i, i + 20).any { it >= 2 }) rel++ }
        return rel to tot
    }

    /** Результаты всех экспериментов (считаются один раз на класс; запись в build/wave-simulation.md). */
    class Sim(
        val avg: List<Double>, val late: Double, val random: Double, val perUserLate: List<Double>, val perUserEarly: List<Double>, val perUserRandom: List<Double>,
        val gaps: List<Int>, val defaultGap: Int, val discoverGap: Int, val newMax: List<Int>, val uniq50: List<Int>, val ent: List<Double>, val maxShare: List<Double>,
        val driftBefore: Double, val driftRec: Double, val relaxedWinShare: Double = 0.0,
    )

    fun runAll(): Sim {
        val blocks = 5
        val n = 100
        val sb = StringBuilder()
        val ts = tastes()
        val engineHit = Array(blocks) { ArrayList<Double>() }
        val perUserLate = Array(ts.size) { ArrayList<Double>() }
        val perUserEarly = Array(ts.size) { ArrayList<Double>() }
        val perUserRandom = Array(ts.size) { ArrayList<Double>() }
        val randomHit = ArrayList<Double>()
        val gaps = ArrayList<Int>(); val uniq50 = ArrayList<Int>(); val ent = ArrayList<Double>(); val maxShare = ArrayList<Double>()
        val relaxedByWin = Array(blocks) { ArrayList<Double>() }
        val relaxed = ArrayList<Double>(); val streaks = ArrayList<Int>(); val priors = ArrayList<Double>(); val newMax = ArrayList<Int>()
        class R1(val ui: Int, val res: SimResult)
        val r1 = par(ts.size * runs) { k ->
            val ui = k / runs; val run = k % runs; val t = ts[ui]
            R1(ui, simulate(user(t, run), WaveSettings(), n))
        }
        var relWin = 0; var totWin = 0
        for (x in r1) {
            val res = x.res; val ui = x.ui
            // ожидаемая доля попаданий (среднее «приязни» сыгранных треков): без шума реакций; случайный выбор из каталога даёт ровно meanP
            for (b in 0 until blocks) engineHit[b] += res.playedP.subList(b * 20, b * 20 + 20).average()
            perUserEarly[ui] += res.playedP.take(20).average(); perUserLate[ui] += res.playedP.drop(40).average()
            randomHit += res.meanP; perUserRandom[ui] += res.meanP
            relaxedWindows(res, 50).let { relWin += it.first; totWin += it.second }
            priors += res.meanP
            gaps += res.minArtistGap; uniq50 += res.artists.takeLast(50).toSet().size; ent += entropy(res.genres.takeLast(50))
            maxShare += res.artists.groupingBy { it }.eachCount().values.max() / n.toDouble()
            relaxed += res.levels.drop(2).sum() / res.levels.sum().toDouble()
            for (b in 0 until blocks) relaxedByWin[b] += res.seqLevels.subList(b * 20, b * 20 + 20).count { it >= 2 } / 20.0
            streaks += res.maxSkipStreak
            newMax += maxNewInWindow(res, 50)
        }
        val avg = engineHit.map { it.average() }
        sb.appendLine("### Эксперимент 1. Рост ожидаемой доли попаданий (режим «по умолчанию», вход выполнен, без онбординга, 100 треков × ${ts.size} пользователей × $runs прогона)")
        sb.appendLine()
        sb.appendLine("| Треки | Ожидаемая доля попаданий (среднее «приязни» сыгранных) |")
        sb.appendLine("|---|---|")
        for (b in 0 until blocks) sb.appendLine("| ${b * 20 + 1}–${b * 20 + 20} | ${pct(avg[b])} |")
        sb.appendLine()
        val late = avg.drop(2).average()
        sb.appendLine("Случайные треки каталога (базовая линия): ${pct(randomHit.average())}; средняя «приязнь» каталога пользователю: ${pct(priors.average())}. Среднее по трекам 41–100: ${pct(late)} (запас над случайным ${f2(late - randomHit.average())}).")
        sb.appendLine()
        sb.appendLine("По пользователям (треки 1–20 → 41–100 / случайные, среднее по прогонам): " +
            ts.indices.joinToString("; ") { "u${it + 1}: ${pct(perUserEarly[it].average())} → ${pct(perUserLate[it].average())} / ${pct(perUserRandom[it].average())}" })
        sb.appendLine()
        sb.appendLine("Разнообразие (по всем прогонам): мин. расстояние между треками одного артиста = ${gaps.min()} (худший случай), уникальных артистов в последних 50 = ${f2(uniq50.average())}, " +
            "энтропия жанров последних 50 = ${f2(ent.average())} бит (макс. 3.0), доля самого частого артиста = ${String.format(Locale.US, "%.1f%%", maxShare.average() * 100)}, " +
            "доля выборов с ослаблением ограничений (уровень ≥2) = ${pct(relaxed.average())}, макс. серия подряд пропусков = ${streaks.max()}, " +
            "макс. «новых» в окне из 20 после 50-го трека = ${newMax.max()}.")
        sb.appendLine()
        sb.appendLine("Окон из 20 (с 50-го трека) с ослаблением ограничений: $relWin из $totWin = ${pct(relWin / totWin.toDouble())}.")
        sb.appendLine()
        sb.appendLine("Доля выборов с ослаблением ограничений (уровень ≥2) по окнам: " + relaxedByWin.joinToString(", ") { pct(it.average()) } + ".")
        sb.appendLine()

        // Эксперимент 2: онбординг + характеры
        val rows = ArrayList<List<String>>()
        var discoverGap = Int.MAX_VALUE; var defaultGap = Int.MAX_VALUE
        if (!quick) for ((name, st) in listOf(
            "По умолчанию" to WaveSettings(), "Любимое" to WaveSettings(character = WaveCharacter.FAVORITE),
            "Незнакомое" to WaveSettings(character = WaveCharacter.DISCOVER), "Популярное" to WaveSettings(character = WaveCharacter.POPULAR),
        )) {
            val hit = ArrayList<Double>(); val first20 = ArrayList<Double>(); val newShare = ArrayList<Double>(); val g = ArrayList<Int>(); val u50 = ArrayList<Int>()
            val cat = if (st.character == WaveCharacter.DISCOVER) bigCatalog else catalog
            for (t in tastes(cat)) {
                val u = user(t, 0, cat)
                val res = simulate(u, st, 100, favorites = t.favArtists.take(3).mapNotNull { cat.artistById[it] })
                hit += rate(res.hits); first20 += rate(res.hits.take(20))
                newShare += res.newArtist.takeLast(50).count { it } / 50.0
                g += res.minArtistGap; u50 += res.artists.takeLast(50).toSet().size
            }
            if (st.character == WaveCharacter.DISCOVER) discoverGap = g.min() else if (st.character == WaveCharacter.DEFAULT) defaultGap = g.min()
            rows += listOf(name, pct(first20.average()), pct(hit.average()), pct(newShare.average()), f2(u50.average()), g.min().toString())
        }
        sb.appendLine("### Эксперимент 2. Характер волны (после онбординга: 3 любимых артиста, 100 треков)")
        sb.appendLine()
        sb.appendLine("| Характер | Попадания, первые 20 | Попадания, все 100 | Новых артистов в последних 50 | Уникальных артистов (посл. 50) | Мин. зазор |")
        sb.appendLine("|---|---|---|---|---|---|")
        for (r in rows) sb.appendLine("| " + r.joinToString(" | ") + " |")
        sb.appendLine()

        // Эксперимент 3: дрейф вкуса (на 61-м треке любимые жанры меняются, любимых артистов нет)
        val driftBefore = ArrayList<Double>(); val driftNow = ArrayList<Double>(); val driftMid = ArrayList<Double>(); val driftRec = ArrayList<Double>()
        val r3 = par(ts.size * runs) { k ->
            val t = ts[k / runs]; val run = k % runs
            val newGenres = catalog.genres.filter { it !in t.likedGenres }.shuffled(Random(t.seed)).take(2).toSet()
            simulate(user(t, run, favs = false), WaveSettings(), 100, driftAt = 60, driftTo = newGenres)
        }
        for (res in r3) {
            driftBefore += res.playedP.subList(40, 60).average()
            driftNow += res.playedP.subList(60, 80).average()
            driftMid += res.playedP.subList(70, 90).average()
            driftRec += res.playedP.subList(80, 100).average()
        }
        sb.appendLine("### Эксперимент 3. Дрейф вкуса, ожидаемая доля попаданий (на 61-м треке любимые жанры меняются на другие)")
        sb.appendLine()
        sb.appendLine("| Окно | Попадания |")
        sb.appendLine("|---|---|")
        sb.appendLine("| 41–60 (до смены) | ${pct(driftBefore.average())} |")
        sb.appendLine("| 61–80 (сразу после смены) | ${pct(driftNow.average())} |")
        sb.appendLine("| 81–100 (21–40 треков после смены) | ${pct(driftRec.average())} |")
        sb.appendLine()

        // Эксперимент 4: гость без онбординга
        val coldHit = ArrayList<Double>()
        if (!quick) for (t in ts) coldHit += rate(simulate(user(t, 0), WaveSettings(), 40, loggedIn = false).hits)
        sb.appendLine("### Эксперимент 4. Гость (нет главной, настроений и библиотеки): попадания в первых 40 треках = ${pct(coldHit.average())}")
        sb.appendLine()

        val mx = java.lang.management.ManagementFactory.getThreadMXBean()
        sb.appendLine("Суммарное CPU-время потоков прогона: ${mx.allThreadIds.sumOf { maxOf(0L, mx.getThreadCpuTime(it)) } / 1_000_000_000} с (на машине без посторонней нагрузки стена ≈ CPU / число ядер пула = 3).")
        File("build").mkdirs()
        File("build/wave-simulation.md").writeText(sb.toString())
        println(sb)

        return Sim(
            avg, late, randomHit.average(), perUserLate.map { it.average() }, perUserEarly.map { it.average() }, perUserRandom.map { it.average() },
            gaps, defaultGap, discoverGap, newMax, uniq50, ent, maxShare, driftBefore.average(), driftRec.average(), relWin / totWin.toDouble(),
        )
    }

    // ─ проверки (строгие пороги, без подгонки под результат) ─
    private val sim get() = shared

    @Test fun hitRateBeatsRandomAndDiversityIsKept() {
        sim; if (quick) return
        val r = sim
        assertTrue("запас над случайным в среднем по трекам 41–100 ≥ +0.20: ${r.late} vs ${r.random}", r.late >= r.random + 0.20)
        // стабильность: КАЖДЫЙ пользователь заметно лучше случайного (+0.10), и у большинства поздние окна лучше первого
        // (у отдельного пользователя 120 испытаний в первом окне — шум ±5%, поэтому «лучше первого» требуем у ≥5 из 6)
        for (i in r.perUserLate.indices) assertTrue("пользователь ${i + 1}: поздние ${r.perUserLate[i]}, случайные ${r.perUserRandom[i]}", r.perUserLate[i] >= r.perUserRandom[i] + 0.10)
        assertTrue("у ≥5 из 6 пользователей поздние окна лучше первого", r.perUserLate.indices.count { r.perUserLate[it] > r.perUserEarly[it] } >= 5)
        assertTrue("мин. зазор между треками артиста (по умолчанию): ${r.defaultGap}, ${r.gaps.min()}", r.gaps.min() >= 8 && r.defaultGap >= 8)
        assertTrue("«Незнакомое»: зазор между артистами ≥ 25: ${r.discoverGap}", r.discoverGap >= 25)
        assertTrue("лимит нового (≤30% в окне из 20, вне окон с ослаблением): ${r.newMax.max()}", r.newMax.max() <= 6)
        assertTrue("доля окон с ослаблением ограничений ≤5%: ${r.relaxedWinShare}", r.relaxedWinShare <= 0.05)
        assertTrue("артистов в последних 50: ${r.uniq50.average()}", r.uniq50.average() >= 20)
        assertTrue("жанровая энтропия: ${r.ent.average()}", r.ent.average() >= 1.0)
        assertTrue("доля самого частого артиста: ${r.maxShare.average()}", r.maxShare.average() <= 0.08)
    }

    @Test fun hitRateGrowsAndDoesNotFallAtTheEnd() {
        sim; if (quick) return
        val avg = sim.avg
        val failures = ArrayList<String>()
        if (avg[4] - avg[0] < 0.10) failures += "рост от первого к последнему окну должен быть ≥ +0.10: ${f2(avg[0])} → ${f2(avg[4])}"
        if (!(avg[4] >= avg[3] - 0.02 && (avg[3] + avg[4]) / 2 >= (avg[1] + avg[2]) / 2 - 0.02 && avg[4] >= avg[2] - 0.02)) failures += "сглаженная кривая не должна падать к концу: окна ${avg.map { f2(it) }}"
        assertTrue(failures.joinToString("; "), failures.isEmpty())
    }

    @Test fun tasteDriftRecovers() {
        sim; if (quick) return
        val r = sim
        assertTrue("после дрейфа восстановление до (до − 0.05) за ≤40 треков: до=${r.driftBefore}, на 21–40 треках после=${r.driftRec}", r.driftRec >= r.driftBefore - 0.05)
    }

    companion object {
        val shared: Sim by lazy { SimulationTest().runAll() }
    }
}

/** Быстрая отладка обучения (не приёмка): `WAVE_QUICKSIM=1` [WAVE_QRUNS=N, WAVE_QMODE=drift|growth|both]; WAVE_P — параметры, см. debugConfig(). */
class QuickSimTest {
    private val on = System.getenv("WAVE_QUICKSIM") != null
    private val runs = System.getenv("WAVE_QRUNS")?.toInt() ?: 24
    private val mode = System.getenv("WAVE_QMODE") ?: "both"
    /** Сдвиг зёрен прогонов (WAVE_QOFF=100): независимая от приёмки выборка для проверки, что настройка не подогнана под зёрна теста. */
    private val off = System.getenv("WAVE_QOFF")?.toInt() ?: 0
    private val catalog = Catalog(perGenre = 10, tracksPerArtist = 20)
    private val pool = java.util.concurrent.Executors.newFixedThreadPool(3) { r -> Thread(r).apply { isDaemon = true } }

    @Test fun quick() {
        if (!on) return
        val ts = (1..6).map { s ->
            val r = Random(s * 31)
            val lg = catalog.genres.shuffled(r).take(2).toSet()
            Triple(s, lg, catalog.artists.filter { it.genre in lg }.shuffled(r).take(3).map { it.id }.toSet())
        }
        fun user(i: Int, run: Int, favs: Boolean) = ts[i].let { (s, lg, fav) -> SyntheticUser(catalog, s * 10 + run + off, lg, if (favs) fav else emptySet(), when (s % 3) { 0 -> true; 1 -> null; else -> false }) }
        val sb = StringBuilder()
        if (mode != "drift") {
            val res = (0 until ts.size * runs).map { k -> pool.submit<SimResult> { simulate(user(k / runs, k % runs, true), WaveSettings(), 100) } }.map { it.get() }
            val w = (0 until 5).map { b -> res.map { it.playedP.subList(b * 20, b * 20 + 20).average() }.average() }
            sb.appendLine("QS growth p-windows: " + w.joinToString(" ") { pct1(it) } + "  growth=" + String.format(Locale.US, "%.4f", w[4] - w[0]) + " late=" + pct(w.drop(2).average()) + " random=" + pct(res.map { it.meanP }.average()))
            sb.appendLine("QS maxShare=" + String.format(Locale.US, "%.2f%%", res.map { it.artists.groupingBy { a -> a }.eachCount().values.max() / 100.0 }.average() * 100) +
                " relaxedWin=" + pct(res.sumOf { r -> (50..(r.seqLevels.size - 20)).count { i -> r.seqLevels.subList(i, i + 20).any { it >= 2 } } }.toDouble() / res.sumOf { r -> (r.seqLevels.size - 70).coerceAtLeast(0) + 1 }))
        }
        if (mode != "growth") {
            val gsets = ArrayList<Pair<Set<String>, Set<String>>>()
            val res = (0 until ts.size * runs).map { k ->
                val i = k / runs; val run = k % runs
                pool.submit<SimResult> {
                    val newG = catalog.genres.filter { it !in ts[i].second }.shuffled(Random(ts[i].first)).take(2).toSet()
                    simulate(user(i, run, false), WaveSettings(), 100, driftAt = 60, driftTo = newG)
                }
            }.map { it.get() }
            for (w in listOf(40 to 60, 80 to 100)) {
                val byCls = HashMap<String, MutableList<Double>>()
                for (r in res) for (j in w.first until w.second) byCls.getOrPut(r.seqClasses[j]) { ArrayList() } += r.playedP[j]
                val tot = byCls.values.sumOf { it.size }.toDouble()
                sb.appendLine("QS drift classes[${w.first},${w.second}): " + byCls.entries.sortedBy { it.key }.joinToString("  ") { "${it.key} ${pct(it.value.size / tot)}/p${pct(it.value.average())}" })
            }
            run {
                val lv = HashMap<String, Int>(); val cl = HashMap<String, Int>()
                for ((k, r) in res.withIndex()) { val i = k / runs
                    for (j in 80 until 100) if (r.genres[j] in ts[i].second) { lv.merge("lvl${r.seqLevels[j]}", 1, Int::plus); cl.merge(r.seqClasses[j] + if (r.engineNew[j]) "+new" else "", 1, Int::plus) } }
                sb.appendLine("QS oldpicks[80,100) levels=${lv.toSortedMap()} classes=${cl.toSortedMap()}")
            }
            for (a in listOf(60 to 80, 80 to 100)) {
                var old = 0; var nw = 0; var oth = 0; var pOld = 0.0; var pNew = 0.0; var pOth = 0.0
                for ((k, r) in res.withIndex()) {
                    val i = k / runs
                    val newG = catalog.genres.filter { it !in ts[i].second }.shuffled(Random(ts[i].first)).take(2).toSet()
                    for (j in a.first until a.second) { val g = r.genres[j]; val p = r.playedP[j]
                        if (g in ts[i].second) { old++; pOld += p } else if (g in newG) { nw++; pNew += p } else { oth++; pOth += p } }
                }
                val tot = (old + nw + oth).toDouble()
                sb.appendLine("QS drift[${a.first},${a.second}) share old=${pct(old / tot)} new=${pct(nw / tot)} other=${pct(oth / tot)}; p old=${pct(pOld / maxOf(1, old))} new=${pct(pNew / maxOf(1, nw))} other=${pct(pOth / maxOf(1, oth))}")
            }
            fun win(a: Int, b: Int) = res.map { it.playedP.subList(a, b).average() }.average()
            sb.appendLine("QS drift p: before=" + pct1(win(40, 60)) + " now=" + pct(win(60, 80)) + " rec=" + pct1(win(80, 100)) + " need>=" + pct1(win(40, 60) - 0.05) + " margin=" + String.format(Locale.US, "%.2f", (win(80, 100) - win(40, 60) + 0.05) * 100) + "pp")
        }
        println(sb); File("build").mkdirs(); File("build/quicksim.txt").writeText(sb.toString())
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class QuickTraceTest {
    @Test fun trace() {
        if (System.getenv("WAVE_QTRACE") == null) return
        val catalog = Catalog(perGenre = 10, tracksPerArtist = 20)
        val r = Random(31)
        val lg = catalog.genres.shuffled(r).take(2).toSet()
        val newG = catalog.genres.filter { it !in lg }.shuffled(Random(1)).take(2).toSet()
        val user = SyntheticUser(catalog, 10, lg, emptySet(), null)
        runTest {
            val rig = Rig(backgroundScope, testScheduler, catalog, seed = 10)
            rig.engine.start(WaveSeed.MyWave, WaveSettings())
            val sb = StringBuilder()
            repeat(100) { i ->
                if (i == 60) user.likedGenres = newG
                val t = rig.engine.next(1).firstOrNull() ?: return@repeat
                val ct = catalog.byId.getValue(t.videoId)
                val b = rig.engine.breakdownForTest(t.videoId)
                val st = rig.engine.sessionForTest!!
                val cl = rig.engine.sequenceForTest().last { it.videoId == t.videoId }
                if (i % 10 == 0 && i >= 50) {
                    val pl = rig.engine.poolForTest().groupingBy { c -> catalog.byId.getValue(c.videoId).artist.genre }.eachCount()
                    val el = rig.engine.eligibleForTest(0).groupingBy { c -> catalog.byId.getValue(c.first.videoId).artist.genre }.eachCount()
                    sb.appendLine("DIAG i=$i refills=${rig.engine.diag.snapshot.value.refillCount} src=${rig.engine.diag.snapshot.value.sources.joinToString { it.name + ":" + it.count }} pivot=${rig.engine.sessionForTest?.lastPivotAt} err=${rig.engine.diag.snapshot.value.errors}")
                    sb.appendLine("REJ i=$i ${rig.engine.rejectStatsForTest(0).entries.sortedByDescending { it.value }}")
                    sb.appendLine("POOL i=$i new=$newG pool=${pl.entries.sortedByDescending { it.value }} elig=${el.entries.sortedByDescending { it.value }}")
                }
                val rr = user.react(rig, t)
                if (i >= 52 && (i < 80 || ct.artist.genre !in user.likedGenres)) sb.appendLine("i=$i ${ct.artist.genre}${if (ct.artist.genre in user.likedGenres) "*" else " "} ${cl.cls} ${if (rr.hit) "HIT" else "-  "} p=${f2(user.p(ct))} tot=${f2(b?.total ?: 0.0)} art=${f2(b?.artist ?: 0.0)} trk=${f2(b?.track ?: 0.0)} tag=${f2(b?.tag ?: 0.0)} graph=${f2(b?.graph ?: 0.0)} style=${f2(b?.style ?: 0.0)} sessA=${f2(b?.sessionArtist ?: 0.0)} nb=${f2(b?.neighbour ?: 0.0)} tags=${ct.track.videoId.let { rig.engine.poolForTest().firstOrNull { c -> c.videoId == it }?.meta?.tags?.keys?.filter { k -> k.startsWith("genre:") } }} taste=${st.taste.artistWeights().size}")
            }
            println(sb); File("build/qtrace.txt").writeText(sb.toString())
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class QuickMoodTraceTest {
    @Test fun trace() {
        if (System.getenv("WAVE_QMOOD") == null) return
        runTest {
            val catalog = Catalog(perGenre = 5)
            val rig = Rig(backgroundScope, testScheduler, catalog)
            rig.engine.start(WaveSeed.MyWave, WaveSettings())
            val sb = StringBuilder()
            suspend fun play(n: Int, tag: String) = repeat(n) {
                val t = rig.engine.next(1).first(); rig.settle(); rig.started(t); rig.completed(t)
                val it2 = rig.engine.sequenceForTest().last { s -> s.videoId == t.videoId }
                val b = rig.engine.breakdownForTest(t.videoId)
                sb.appendLine("$tag ${catalog.byId.getValue(t.videoId).artist.mood} ${it2.cls} ${it2.source} lvl=${it2.level} set=${f2(b?.setting ?: 0.0)} style=${f2(b?.style ?: 0.0)} tot=${f2(b?.total ?: 0.0)} tags=${it2.meta.tags.keys.filter { k -> k.startsWith("mood") }}")
            }
            play(30, "A")
            rig.engine.updateSettings(WaveSettings(mood = WaveMood.SAD)); rig.settle()
            sb.appendLine("POOL " + rig.engine.poolForTest().groupingBy { c -> c.source }.eachCount() + " sadTagged=" + rig.engine.poolForTest().count { c -> c.meta.tags.containsKey("mood:sad") } + " diag=" + rig.engine.diag.snapshot.value.sources.joinToString { it.name + ":" + it.count })
            play(30, "B")
            println(sb); File("build/qmood.txt").writeText(sb.toString())
        }
    }
}

/** Диагностика дрейфа (не приёмка): `WAVE_QOLD=1` — разбор score «старых» (до дрейфа любимых) жанров в окне 21–40 треков после смены вкуса. */
@OptIn(ExperimentalCoroutinesApi::class)
class QuickOldPicksTest {
    @Test fun oldPicks() {
        if (System.getenv("WAVE_QOLD") == null) return
        val catalog = Catalog(perGenre = 10, tracksPerArtist = 20)
        val sb = StringBuilder()
        val agg = HashMap<String, DoubleArray>(); var n = 0; var all = 0; var withTag = 0
        for (s in 1..6) for (run in 0 until 6) {
            val r = Random(s * 31)
            val lg = catalog.genres.shuffled(r).take(2).toSet()
            val newG = catalog.genres.filter { it !in lg }.shuffled(Random(s)).take(2).toSet()
            val user = SyntheticUser(catalog, s * 10 + run, lg, emptySet(), when (s % 3) { 0 -> true; 1 -> null; else -> false })
            runTest {
                val rig = Rig(backgroundScope, testScheduler, catalog, seed = s * 10 + run)
                rig.engine.start(WaveSeed.MyWave, WaveSettings())
                repeat(100) { i ->
                    if (i == 60) user.likedGenres = newG
                    val t = rig.engine.next(1).firstOrNull() ?: return@repeat
                    val ct = catalog.byId.getValue(t.videoId)
                    val b = rig.engine.breakdownForTest(t.videoId)
                    if (i in 80 until 100) {
                        all++
                        if (ct.artist.genre in lg && b != null) {
                            n++
                            val hasTag = rig.engine.poolForTest().firstOrNull { it.videoId == t.videoId }?.meta?.tags?.keys?.any { it.startsWith("genre:") } == true
                            if (hasTag) withTag++
                            val cls = rig.engine.sequenceForTest().last { it.videoId == t.videoId }.cls?.name ?: "-"
                            val a = agg.getOrPut(cls) { DoubleArray(9) }
                            a[0] += 1.0; a[1] += b.total; a[2] += b.artist; a[3] += b.graph; a[4] += b.style; a[5] += b.sessionArtist; a[6] += b.neighbour; a[7] += b.tag; a[8] += b.source
                        }
                    }
                    user.react(rig, t)
                }
            }
        }
        sb.appendLine("OLD picks in [80,100): $n of $all, with genre tag: $withTag")
        for ((k, a) in agg.entries.sortedBy { it.key }) sb.appendLine("  $k n=${a[0].toInt()} tot=${f2(a[1] / a[0])} art=${f2(a[2] / a[0])} graph=${f2(a[3] / a[0])} style=${f2(a[4] / a[0])} sessA=${f2(a[5] / a[0])} nb=${f2(a[6] / a[0])} tag=${f2(a[7] / a[0])} src=${f2(a[8] / a[0])}")
        println(sb); File("build/qold.txt").writeText(sb.toString())
    }
}
