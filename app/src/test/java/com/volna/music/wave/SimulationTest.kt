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

/** Синтетический пользователь со скрытыми предпочтениями: любимые жанры, любимые артисты, предпочитаемый язык. */
class SyntheticUser(val catalog: Catalog, val seed: Int, var likedGenres: Set<String>, val favArtists: Set<String>, val ruLover: Boolean?) {
    private val rnd = Random(seed)

    /** Вероятность, что пользователю понравится трек. */
    fun p(t: Catalog.CTrack): Double {
        val a = t.artist
        var p = when {
            a.id in favArtists -> 0.92
            a.genre in likedGenres -> 0.62
            else -> 0.07
        }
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
)

@OptIn(ExperimentalCoroutinesApi::class)
private fun simulate(
    user: SyntheticUser, settings: WaveSettings, n: Int, favorites: List<Catalog.CArtist> = emptyList(),
    loggedIn: Boolean = true, driftAt: Int? = null, driftTo: Set<String> = emptySet(), baseline: Boolean = false,
): SimResult {
    var result: SimResult? = null
    runTest {
        val rig = Rig(backgroundScope, testScheduler, user.catalog, loggedIn = loggedIn, seed = user.seed)
        if (favorites.isNotEmpty()) rig.engine.setFavoriteArtists(favorites.map { ArtistSummary(it.id, it.name) })
        val hits = ArrayList<Boolean>(); val artists = ArrayList<String>(); val genres = ArrayList<String>()
        val playedP = ArrayList<Double>(); val seen = HashSet<String>(); val newFlags = ArrayList<Boolean>()
        var likes = 0; var skips = 0; var streak = 0; var maxStreak = 0
        val rnd = Random(user.seed + 999)
        if (!baseline) rig.engine.start(WaveSeed.MyWave, settings)
        repeat(n) { i ->
            if (driftAt != null && i == driftAt) user.likedGenres = driftTo
            val t = if (baseline) user.catalog.tracks[rnd.nextInt(user.catalog.tracks.size)].track else rig.engine.next(1).firstOrNull() ?: return@repeat
            val ct = user.catalog.byId.getValue(t.videoId)
            val r = user.react(rig, t)
            hits += r.hit; if (r.liked) likes++
            if (r.hit) streak = 0 else { skips++; streak++; maxStreak = maxOf(maxStreak, streak) }
            artists += ct.artist.id; genres += ct.artist.genre; playedP += user.p(ct)
            newFlags += seen.add(ct.artist.id)
        }
        var gap = Int.MAX_VALUE; val last = HashMap<String, Int>()
        for ((i, a) in artists.withIndex()) { last[a]?.let { gap = minOf(gap, i - it) }; last[a] = i }
        result = SimResult(hits, artists, genres, likes, skips, newFlags, gap, if (baseline) emptyList() else rig.engine.levelCounts.toList(), maxStreak, user.meanP(), playedP)
    }
    return result!!
}

private fun entropy(items: List<String>): Double {
    val c = items.groupingBy { it }.eachCount().values.map { it.toDouble() / items.size }
    return -c.sumOf { it * ln(it) } / ln(2.0)
}

private fun rate(l: List<Boolean>) = l.count { it } / l.size.toDouble()
private fun pct(x: Double) = String.format(Locale.US, "%.0f%%", x * 100)
private fun f2(x: Double) = String.format(Locale.US, "%.2f", x)

class SimulationTest {
    private val catalog = Catalog()
    private fun users(): List<SyntheticUser> {
        val genres = catalog.genres
        return (1..6).map { s ->
            val r = Random(s * 31)
            val lg = genres.shuffled(r).take(2).toSet()
            val fav = catalog.artists.filter { it.genre in lg }.shuffled(r).take(3).map { it.id }.toSet()
            SyntheticUser(catalog, s, lg, fav, ruLover = when (s % 3) { 0 -> true; 1 -> null; else -> false })
        }
    }

    @Test fun hitRateGrowsAndDiversityIsKept() {
        val blocks = 5
        val n = 100
        val sb = StringBuilder()
        val us = users()
        val engineHit = Array(blocks) { ArrayList<Double>() }
        val baseHit = ArrayList<Double>()
        val randomHit = ArrayList<Double>()
        val gaps = ArrayList<Int>(); val uniq50 = ArrayList<Int>(); val ent = ArrayList<Double>(); val maxShare = ArrayList<Double>()
        val relaxed = ArrayList<Double>(); val streaks = ArrayList<Int>(); val priors = ArrayList<Double>()
        for (u in us) {
            val res = simulate(SyntheticUser(catalog, u.seed, u.likedGenres, u.favArtists, u.ruLover), WaveSettings(), n)
            for (b in 0 until blocks) engineHit[b] += rate(res.hits.subList(b * 20, b * 20 + 20))
            val rnd = simulate(SyntheticUser(catalog, u.seed, u.likedGenres, u.favArtists, u.ruLover), WaveSettings(), n, baseline = true)
            randomHit += rate(rnd.hits)
            priors += res.meanP
            gaps += res.minArtistGap; uniq50 += res.artists.takeLast(50).toSet().size; ent += entropy(res.genres.takeLast(50))
            maxShare += res.artists.groupingBy { it }.eachCount().values.max() / n.toDouble()
            relaxed += res.levels.drop(2).sum() / res.levels.sum().toDouble()
            streaks += res.maxSkipStreak
        }
        val avg = engineHit.map { it.average() }
        sb.appendLine("### Эксперимент 1. Рост попаданий (режим «по умолчанию», вход выполнен, без онбординга, 100 треков × ${us.size} пользователей)")
        sb.appendLine()
        sb.appendLine("| Треки | Доля попаданий (дослушал/лайк) |")
        sb.appendLine("|---|---|")
        for (b in 0 until blocks) sb.appendLine("| ${b * 20 + 1}–${b * 20 + 20} | ${pct(avg[b])} |")
        sb.appendLine()
        sb.appendLine("Случайные треки каталога (базовая линия): ${pct(randomHit.average())}; средняя «приязнь» каталога пользователю: ${pct(priors.average())}.")
        sb.appendLine()
        sb.appendLine("Разнообразие (среднее по пользователям): мин. расстояние между треками одного артиста = ${gaps.min()} (худший случай), уникальных артистов в последних 50 = ${f2(uniq50.average())}, " +
            "энтропия жанров последних 50 = ${f2(ent.average())} бит (макс. 3.0), доля самого частого артиста = ${pct(maxShare.average())}, " +
            "доля выборов с ослаблением ограничений (уровень ≥2) = ${pct(relaxed.average())}, макс. серия подряд пропусков = ${streaks.max()}.")
        sb.appendLine()

        // Эксперимент 2: онбординг + характеры
        val fav = us.map { u -> u.favArtists.take(3).mapNotNull { catalog.artistById[it] } }
        val rows = ArrayList<List<String>>()
        for ((name, st) in listOf(
            "По умолчанию" to WaveSettings(), "Любимое" to WaveSettings(character = WaveCharacter.FAVORITE),
            "Незнакомое" to WaveSettings(character = WaveCharacter.DISCOVER), "Популярное" to WaveSettings(character = WaveCharacter.POPULAR),
        )) {
            val hit = ArrayList<Double>(); val first20 = ArrayList<Double>(); val newShare = ArrayList<Double>(); val g = ArrayList<Int>(); val u50 = ArrayList<Int>()
            for ((i, u) in us.withIndex()) {
                val res = simulate(SyntheticUser(catalog, u.seed, u.likedGenres, u.favArtists, u.ruLover), st, 100, favorites = fav[i])
                hit += rate(res.hits); first20 += rate(res.hits.take(20))
                newShare += res.newArtist.takeLast(50).count { it } / 50.0
                g += res.minArtistGap; u50 += res.artists.takeLast(50).toSet().size
            }
            rows += listOf(name, pct(first20.average()), pct(hit.average()), pct(newShare.average()), f2(u50.average()), g.min().toString())
        }
        sb.appendLine("### Эксперимент 2. Характер волны (после онбординга: 3 любимых артиста, 100 треков)")
        sb.appendLine()
        sb.appendLine("| Характер | Попадания, первые 20 | Попадания, все 100 | Новых артистов в последних 50 | Уникальных артистов (посл. 50) | Мин. зазор |")
        sb.appendLine("|---|---|---|---|---|---|")
        for (r in rows) sb.appendLine("| " + r.joinToString(" | ") + " |")
        sb.appendLine()

        // Эксперимент 3: дрейф вкуса
        val drift = ArrayList<Double>(); val driftBefore = ArrayList<Double>(); val driftAfter = ArrayList<Double>()
        for (u in us) {
            val nu = SyntheticUser(catalog, u.seed, u.likedGenres, emptySet(), u.ruLover)
            val newGenres = catalog.genres.filter { it !in u.likedGenres }.shuffled(Random(u.seed)).take(2).toSet()
            val res = simulate(nu, WaveSettings(), 160, driftAt = 80, driftTo = newGenres)
            driftBefore += rate(res.hits.subList(60, 80))
            drift += rate(res.hits.subList(80, 100))
            driftAfter += rate(res.hits.subList(140, 160))
        }
        sb.appendLine("### Эксперимент 3. Дрейф вкуса (на 81-м треке любимые жанры меняются на другие)")
        sb.appendLine()
        sb.appendLine("| Окно | Попадания |")
        sb.appendLine("|---|---|")
        sb.appendLine("| 61–80 (до смены) | ${pct(driftBefore.average())} |")
        sb.appendLine("| 81–100 (сразу после смены) | ${pct(drift.average())} |")
        sb.appendLine("| 141–160 (через 60 треков) | ${pct(driftAfter.average())} |")
        sb.appendLine()

        // Эксперимент 4: гость без онбординга
        val coldHit = ArrayList<Double>()
        for (u in us) coldHit += rate(simulate(SyntheticUser(catalog, u.seed, u.likedGenres, u.favArtists, u.ruLover), WaveSettings(), 40, loggedIn = false).hits)
        sb.appendLine("### Эксперимент 4. Гость (нет главной, настроений и библиотеки): попадания в первых 40 треках = ${pct(coldHit.average())}")
        sb.appendLine()

        File("build").mkdirs()
        File("build/wave-simulation.md").writeText(sb.toString())
        println(sb)

        // ─ проверки ─
        val early = avg[0]; val late = (avg[2] + avg[3] + avg[4]) / 3
        assertTrue("попадания должны расти: первые 20 = $early, треки 41–100 = $late", late > early + 0.05)
        assertTrue("волна лучше случайных треков: ${avg[4]} vs ${randomHit.average()}", avg[4] > randomHit.average() + 0.05)
        assertTrue("мин. зазор между треками артиста: ${gaps.min()}", gaps.min() >= 4)
        assertTrue("артистов в последних 50: ${uniq50.average()}", uniq50.average() >= 20)
        assertTrue("жанровая энтропия: ${ent.average()}", ent.average() >= 1.0)
        assertTrue("доля самого частого артиста: ${maxShare.average()}", maxShare.average() <= 0.08)
        assertTrue("после дрейфа попадания восстанавливаются: ${driftAfter.average()} vs сразу ${drift.average()}", driftAfter.average() >= drift.average() - 0.02)
    }
}
