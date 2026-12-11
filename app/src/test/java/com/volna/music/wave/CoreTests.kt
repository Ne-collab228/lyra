package com.volna.music.wave

import com.volna.music.domain.*
import com.volna.music.domain.model.*
import com.volna.music.wave.core.*
import org.junit.Assert.*
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.tanh

private fun track(id: String, title: String, artist: String = "Artist", artistId: String? = "A_$artist", album: String? = null, explicit: Boolean = false) =
    Track(id, title, listOf(ArtistRef(artistId, artist)), album?.let { AlbumRef("AL_$it", it) }, 200_000, isExplicit = explicit)

class SignalsTest {
    private val cfg = WaveConfig()

    @Test fun baseWeightsFollowTable() {
        assertEquals(1.0, Signals.complete(cfg, 200_000, 200_000).weight, 1e-9)
        assertEquals(0.3, Signals.baseByFraction(cfg, 0.6, 120_000), 1e-9)
        assertEquals(-0.1, Signals.baseByFraction(cfg, 0.3, 60_000), 1e-9)
        assertEquals(-0.5, Signals.baseByFraction(cfg, 0.15, 30_000), 1e-9)
        assertEquals(-0.8, Signals.baseByFraction(cfg, 0.02, 4_000), 1e-9)
        // менее 5 секунд — «ранний», даже если доля большая (короткий трек)
        assertEquals(-0.8, Signals.baseByFraction(cfg, 0.1, 4_000), 1e-9)
    }

    @Test fun accidentalSkipHasZeroWeight() {
        val r = Signals.skip(cfg, 1_000, 200_000, false, 1, WaveCharacter.DEFAULT, false, true)
        assertTrue(r.accidental); assertEquals(0.0, r.weight, 0.0)
    }

    @Test fun skipOfKnownTrackIsWeakened() {
        val plain = Signals.skip(cfg, 20_000, 200_000, false, 1, WaveCharacter.DEFAULT, false, true).weight
        val known = Signals.skip(cfg, 20_000, 200_000, true, 1, WaveCharacter.DEFAULT, false, true).weight
        assertEquals(-0.5, plain, 1e-9)
        assertEquals(-0.15, known, 1e-9)
    }

    @Test fun skipStreakEscalatesAndIsCapped() {
        fun w(streak: Int, pos: Long = 2_000) = Signals.skip(cfg, pos, 200_000, false, streak, WaveCharacter.DEFAULT, false, true).weight
        assertEquals(-0.8, w(1), 1e-9)
        assertEquals(-0.96, w(2), 1e-9)
        assertEquals(-1.2, w(3), 1e-9)           // -0.8 * 1.5 = -1.2: ровно потолок
        assertEquals(-1.2, w(9), 1e-9)           // потолок
    }

    @Test fun discoverAndColdStartModifiers() {
        val base = Signals.skip(cfg, 20_000, 200_000, false, 1, WaveCharacter.DEFAULT, false, true).weight
        val disc = Signals.skip(cfg, 20_000, 200_000, false, 1, WaveCharacter.DISCOVER, false, true).weight
        val cold = Signals.skip(cfg, 20_000, 200_000, false, 1, WaveCharacter.DEFAULT, true, true).weight
        val outside = Signals.skip(cfg, 20_000, 200_000, false, 1, WaveCharacter.DEFAULT, false, false).weight
        assertEquals(base * 0.5, disc, 1e-9)
        assertEquals(base * 1.5, cold, 1e-9)
        assertEquals(base * 0.4, outside, 1e-9)
        assertEquals(3.6, Signals.like(cfg, WaveCharacter.DISCOVER), 1e-9)
    }
}

class DecayTest {
    private val cfg = WaveConfig()
    private val t0 = 1_700_000_000_000L

    @Test fun positiveHalvesEvery45Days() {
        val c = Cell().add(2.0, t0, cfg)
        assertEquals(2.0, c.value(t0, cfg), 1e-9)
        assertEquals(1.0, c.value(t0 + 45 * DAY_MS, cfg), 1e-6)
        assertEquals(0.5, c.value(t0 + 90 * DAY_MS, cfg), 1e-6)
    }

    @Test fun negativeDecaysSlowerThanPositive() {
        val neg = Cell().add(-2.0, t0, cfg)
        assertEquals(-1.0, neg.value(t0 + 120 * DAY_MS, cfg), 1e-6)
        val pos = Cell().add(2.0, t0, cfg)
        assertTrue(abs(neg.value(t0 + 60 * DAY_MS, cfg)) > abs(pos.value(t0 + 60 * DAY_MS, cfg)))
    }

    @Test fun artistDislikeDecaysOverAYear() {
        val c = Cell().add(-6.0, t0, cfg, strong = true)
        assertEquals(-3.0, c.value(t0 + 365 * DAY_MS, cfg), 1e-6)
    }

    @Test fun contributionsCombineAfterDecay() {
        var c = Cell().add(3.0, t0, cfg)
        c = c.add(-1.0, t0 + 45 * DAY_MS, cfg)
        // 3 * 0.5 - 1 = 0.5
        assertEquals(0.5, c.value(t0 + 45 * DAY_MS, cfg), 1e-6)
    }

    @Test fun pastEventIsAlreadyDecayed() {
        // импорт «лайка двухнедельной давности»: вклад меньше, чем у свежего
        val fresh = Cell().add(3.0, t0, cfg).value(t0, cfg)
        val old = Cell(lastUpdated = t0).add(3.0, t0 - 45 * DAY_MS, cfg).value(t0, cfg)
        assertEquals(fresh / 2, old, 1e-6)
    }

    @Test fun sessionVectorDecaysPerTrack() {
        val s = WaveSession("s", WaveSeed.MyWave, WaveSettings(), 0)
        s.updateVec(0.8, mapOf("genre:rock" to 1f), 1.0)
        s.updateVec(0.8, emptyMap(), 0.0)
        assertEquals(0.8f, s.sessionVec["genre:rock"]!!, 1e-6f)
        repeat(3) { s.updateVec(0.8, emptyMap(), 0.0) }
        // период полураспада ≈ 3 трека: 0.8^4 ≈ 0.41, 0.8^3 = 0.51
        assertEquals(0.41f, s.sessionVec["genre:rock"]!!, 0.01f)
    }

    @Test fun profileNormalizesWithTanh() {
        val p = WaveProfile(cfg)
        p.applyWeight("a1", "v1", mapOf("genre:rock" to 1f), 3.0, t0, 0)
        assertEquals(tanh(3.0 / 6.0), p.artistAffinity("a1", 0, t0), 1e-9)
        assertEquals(tanh(3.0 / 6.0), p.trackAffinity("v1", t0), 1e-9)
        assertEquals(tanh(3.0 / 6.0), p.tagAffinity("genre:rock", 0, t0), 1e-9)
        assertTrue(p.artistAffinity("a1", 0, t0 + 200 * DAY_MS) < 0.05)
    }

    @Test fun contextBucketBlendsOnlyWhenMature() {
        val p = WaveProfile(cfg)
        // 40 событий в корзине 3 и 60 всего → контекст включается: 0.7·global + 0.3·ctx
        repeat(60) { p.registerEvent(3, t0) }
        p.applyWeight("a1", "v1", emptyMap(), 6.0, t0, 3)      // global 6, ctx3 6
        p.applyWeight("a1", "v1", emptyMap(), 6.0, t0, 5)      // global 12, ctx5 6
        val g = 12.0
        val blended3 = 0.7 * 12.0 + 0.3 * 6.0
        assertEquals(tanh(blended3 / 6.0), p.artistAffinity("a1", 3, t0), 1e-9)
        // корзина 5 «не созрела» (0 событий) → только global
        assertEquals(tanh(g / 6.0), p.artistAffinity("a1", 5, t0), 1e-9)
    }

    @Test fun ctxBucketCoversDaypartAndWeekend() {
        val tz = TimeZone.getTimeZone("UTC")
        fun ms(y: Int, m: Int, d: Int, h: Int) = Calendar.getInstance(tz).apply { clear(); set(y, m, d, h, 0) }.timeInMillis
        // 2026-12-14 — понедельник, 2026-12-12 — суббота
        assertEquals(1, ctxBucketOf(ms(2026, Calendar.DECEMBER, 14, 3), tz))
        assertEquals(2, ctxBucketOf(ms(2026, Calendar.DECEMBER, 14, 8), tz))
        assertEquals(3, ctxBucketOf(ms(2026, Calendar.DECEMBER, 14, 15), tz))
        assertEquals(4, ctxBucketOf(ms(2026, Calendar.DECEMBER, 14, 21), tz))
        assertEquals(5, ctxBucketOf(ms(2026, Calendar.DECEMBER, 12, 3), tz))
        assertEquals(8, ctxBucketOf(ms(2026, Calendar.DECEMBER, 12, 21), tz))
    }
}

class TagHeuristicsTest {
    private val cfg = WaveConfig()
    private val now = 0L

    @Test fun cyrillicIsRussianLatinIsForeign() {
        val ru = TagHeuristics.build(track("1", "Ночной город", "Кирилл Лунин"), cfg, now)
        assertTrue(ru.ruConf >= 0.6f)
        val en = TagHeuristics.build(track("2", "Night City", "Iron Meridian"), cfg, now)
        assertEquals(0f, en.ruConf, 0f)
        assertEquals(0.4f, en.tags[Tags.LANG_FOREIGN]!!, 1e-6f)
    }

    @Test fun ukrainianAndKoreanAreNotRussian() {
        val uk = TagHeuristics.build(track("1", "Їжак у тумані", "Океан Ельзи"), cfg, now)
        assertEquals(0f, uk.ruConf, 0f)
        assertTrue(uk.tags.containsKey("lang:uk"))
        val ko = TagHeuristics.build(track("2", "사랑해", "방탄"), cfg, now)
        assertTrue(ko.tags.containsKey("lang:ko")); assertTrue(ko.tags.containsKey(Tags.LANG_FOREIGN))
    }

    @Test fun artistLanguageOverridesWeakLatinScript() {
        val m = TagHeuristics.build(track("1", "Beverly Hills", "Zivert"), cfg, now, artistLang = "ru")
        assertTrue(m.ruConf >= 0.6f)
        // но уверенный кириллический трек не переопределяется
        val cyr = TagHeuristics.build(track("2", "Привет", "Кто-то"), cfg, now, artistLang = "foreign")
        assertTrue(cyr.ruConf >= 0.6f)
    }

    @Test fun instrumentalKeywords() {
        assertTrue(TagHeuristics.build(track("1", "Summer Waltz (Instrumental)"), cfg, now).instrumental >= 0.6f)
        assertTrue(TagHeuristics.build(track("2", "Минус для караоке"), cfg, now).instrumental >= 0.6f)
        assertTrue(TagHeuristics.build(track("3", "Piano Sonata No. 14"), cfg, now).instrumental >= 0.4f)
        assertEquals(0f, TagHeuristics.build(track("4", "Just a Love Song"), cfg, now).instrumental, 0f)
    }

    @Test fun moodKeywordsAreWeak() {
        val m = TagHeuristics.build(track("1", "Грустная баллада"), cfg, now)
        assertEquals(0.3f, m.tags[Tags.MOOD_SAD]!!, 1e-6f)
        val e = TagHeuristics.build(track("2", "Party Rush", "X"), cfg, now)
        assertTrue(e.tags.containsKey(Tags.MOOD_ENERGETIC))
    }

    @Test fun categoryTagsCoverActivitiesMoodsGenresAndRegion() {
        assertTrue(TagHeuristics.categoryTags("Workout").containsKey(Tags.ACT_WORKOUT))
        assertTrue(TagHeuristics.categoryTags("Тренировка").containsKey(Tags.ACT_WORKOUT))
        assertTrue(TagHeuristics.categoryTags("Sleep").containsKey(Tags.ACT_SLEEP))
        assertTrue(TagHeuristics.categoryTags("Focus").containsKey(Tags.ACT_WORK))
        assertTrue(TagHeuristics.categoryTags("Sad").containsKey(Tags.MOOD_SAD))
        val rr = TagHeuristics.categoryTags("Русский рок")
        assertTrue(rr.containsKey("genre:rock")); assertEquals(0.8f, rr[Tags.LANG_RU]!!, 1e-6f)
        assertTrue(TagHeuristics.categoryTags("K-Pop").containsKey("lang:ko"))
        assertFalse(TagHeuristics.categoryTags("Популярное").containsKey("genre:pop"))   // «поп» только целое слово
    }

    @Test fun moodPlaylistTagsGetWeight06AndSumUpToOne() {
        val t = track("1", "Something")
        val m = TagHeuristics.build(t, cfg, now, labels = listOf(TagLabel("Sad", TagSource.MOOD_PL), TagLabel("Sad songs", TagSource.MOOD_PL)))
        assertEquals(1.0f, m.tags[Tags.MOOD_SAD]!!, 1e-6f)        // 0.6 + 0.6, потолок 1
        val one = TagHeuristics.build(t, cfg, now, labels = listOf(TagLabel("Sad", TagSource.MOOD_PL)))
        assertEquals(0.6f, one.tags[Tags.MOOD_SAD]!!, 1e-6f)
    }

    @Test fun remixAndLiveFlags() {
        assertTrue(TagHeuristics.build(track("1", "Song (DJ X Remix)"), cfg, now).isRemix)
        assertTrue(TagHeuristics.build(track("2", "Song - Live at Wembley"), cfg, now).isLive)
        assertFalse(TagHeuristics.build(track("3", "Alive"), cfg, now).isLive)
    }

    @Test fun normKeyMergesAudioAndVideoVersions() {
        val a = TagHeuristics.normKey("Bohemian Rhapsody (Official Video)", "Queen")
        val b = TagHeuristics.normKey("Bohemian Rhapsody [HD]", "Queen")
        val c = TagHeuristics.normKey("Bohemian Rhapsody - Remastered 2011", "Queen")
        val d = TagHeuristics.normKey("Bohemian Rhapsody (Lyrics)", "Queen")
        assertEquals(a, b); assertEquals(a, c); assertEquals(a, d)
        assertNotEquals(a, TagHeuristics.normKey("Bohemian Rhapsody (Remix)", "Queen"))
    }

    @Test fun radioPropagationFillsUntaggedNeighbours() {
        val tagged = (1..4).map { TagHeuristics.build(track("t$it", "Thing $it"), cfg, now, labels = listOf(TagLabel("Sad", TagSource.MOOD_PL))) }
        val plain = TagHeuristics.build(track("p", "Whatever"), cfg, now)
        val out = TagHeuristics.propagate(tagged + plain, null, cfg)
        val p = out.last()
        assertTrue(p.tagEntries.any { it.source == TagSource.RADIO_PROP && it.tag == Tags.MOOD_SAD })
        assertEquals(0.3f, p.tags[Tags.MOOD_SAD]!!, 0.05f)      // 0.6 * 0.5
        assertEquals(tagged.map { it.tagEntries }, out.take(4).map { it.tagEntries })   // размеченные не меняются
    }

    @Test fun artistLangIndexVotes() {
        val idx = ArtistLangIndex()
        repeat(3) { idx.observe(TagHeuristics.build(track("r$it", "Привет $it", "Зиверт", "z"), cfg, now)) }
        assertEquals("ru", idx.hint("z"))
        assertNull(idx.hint("unknown"))
    }
}

class ScorerTest {
    private val cfg = WaveConfig()
    private val t0 = 1_800_000_000_000L

    private fun cand(id: String, title: String, artist: String, src: CandSource = CandSource.R_TRK, labels: List<TagLabel> = emptyList()): Candidate {
        val m = TagHeuristics.build(track(id, title, artist), cfg, t0, labels)
        return Candidate(m, src, null, t0, 0.5f)
    }

    private fun scorer(profile: WaveProfile, settings: WaveSettings = WaveSettings(), session: WaveSession = WaveSession("s", WaveSeed.MyWave, settings, t0)): Triple<Scorer, WaveSession, WaveParams> {
        session.settings = settings
        val params = WaveParams.resolve(cfg, session, profile)
        return Triple(Scorer(cfg, profile, session, params, t0, 0), session, params)
    }

    @Test fun scoreIsTheDocumentedSumOfTerms() {
        val p = WaveProfile(cfg)
        val c = cand("v1", "Neutral Song", "Artist A")
        p.applyWeight(c.meta.artistKey, "other", c.meta.tags, 3.0, t0, 0)
        val (sc, _, _) = scorer(p)
        val b = sc.breakdown(c)
        assertEquals(cfg.aArt * tanh(3.0 / 6), b.artist, 1e-9)
        assertEquals(0.0, b.track, 1e-9)
        assertEquals(cfg.aTag * 1.0, b.tag, 1e-6)                       // теги трека = тем, что в профиле → cos = 1
        assertEquals(0.0, b.session, 1e-9)
        assertEquals(0.0, b.setting, 1e-9)                              // настроек нет
        assertEquals(cfg.aSrc * 0.7, b.source, 1e-9)                    // DEFAULT, R_TRK → 0.7
        val noveltyExpected = cfg.aNov * (1 - 0.0) * 0.35               // артист не слушался → novelty = 1
        assertEquals(noveltyExpected, b.novelty, 1e-9)
        assertEquals(b.artist + b.track + b.tag + b.session + b.setting + b.source + b.novelty + b.fresh + b.seed - b.penalty, b.total, 1e-9)
    }

    @Test fun likedArtistOutranksUnknownOneAndDislikedIsLast() {
        val p = WaveProfile(cfg)
        val liked = cand("v1", "Song", "Loved")
        val unknown = cand("v2", "Song 2", "Unknown")
        val hated = cand("v3", "Song 3", "Hated")
        p.applyWeight(liked.meta.artistKey, "x1", liked.meta.tags, 4.0, t0, 0)
        p.applyStrongArtistPenalty(hated.meta.artistKey, -6.0, t0, 0)
        val (sc, _, _) = scorer(p)
        assertTrue(sc.score(liked) > sc.score(unknown))
        assertTrue(sc.score(unknown) > sc.score(hated))
    }

    @Test fun noveltyTermScalesWithCharacterAndFamiliarity() {
        val p = WaveProfile(cfg)
        val known = cand("v1", "Known", "Known Artist")
        repeat(5) { p.markPlayed(TagHeuristics.build(track("old$it", "Old $it", "Known Artist"), cfg, t0), t0) }
        val fresh = cand("v2", "Fresh", "Fresh Artist")
        val (disc, _, _) = scorer(p, WaveSettings(character = WaveCharacter.DISCOVER))
        val (fav, _, _) = scorer(p, WaveSettings(character = WaveCharacter.FAVORITE))
        assertEquals(0.0, disc.breakdown(known).novelty, 1e-9)                       // артист слушался 5 раз
        assertEquals(cfg.aNov * 1.0, disc.breakdown(fresh).novelty, 1e-9)
        assertEquals(cfg.aNov * 0.10, fav.breakdown(fresh).novelty, 1e-9)
    }

    @Test fun settingsMatchMoodLanguageAndActivity() {
        val p = WaveProfile(cfg)
        val sad = cand("v1", "Slow thing", "Artist", labels = listOf(TagLabel("Sad", TagSource.MOOD_PL)))
        val energetic = cand("v2", "Other thing", "Artist 2", labels = listOf(TagLabel("Energize", TagSource.MOOD_PL)))
        val untagged = cand("v3", "Plain", "Artist 3")
        val (sc, _, _) = scorer(p, WaveSettings(mood = WaveMood.SAD))
        assertTrue(sc.moodMatch(sad.meta) > 0.8)
        assertTrue(sc.moodMatch(energetic.meta) < 0.2)
        assertEquals(cfg.neutralSettingMatch, sc.moodMatch(untagged.meta), 1e-9)   // нейтраль 0.3, а не 0

        val ru = cand("v4", "Привет", "Друг"); val en = cand("v5", "Hello", "Friend")
        val (rs, _, _) = scorer(p, WaveSettings(language = WaveLanguage.RUSSIAN))
        assertTrue(rs.languageOk(ru.meta)); assertFalse(rs.languageOk(en.meta))
        val (fs, _, _) = scorer(p, WaveSettings(language = WaveLanguage.FOREIGN))
        assertTrue(fs.languageOk(en.meta)); assertFalse(fs.languageOk(ru.meta))
        val ins = cand("v6", "Piano Sonata (Instrumental)", "Composer")
        val (isc, _, _) = scorer(p, WaveSettings(language = WaveLanguage.INSTRUMENTAL))
        assertTrue(isc.languageOk(ins.meta)); assertFalse(isc.languageOk(en.meta))

        val workout = cand("v7", "Run", "A", labels = listOf(TagLabel("Workout", TagSource.MOOD_PL)))
        val calm = cand("v8", "Waves", "B", labels = listOf(TagLabel("Chill", TagSource.MOOD_PL)))
        val (ac, _, _) = scorer(p, WaveSettings(activity = WaveActivity.WORKOUT))
        assertTrue(ac.activityMatch(workout.meta) > 0.5)
        assertTrue(ac.activityMatch(workout.meta) > ac.activityMatch(calm.meta))
    }

    @Test fun sleepExcludesExplicitAndEnergetic() {
        val p = WaveProfile(cfg)
        val (sc, _, _) = scorer(p, WaveSettings(activity = WaveActivity.SLEEP))
        val explicit = Candidate(TagHeuristics.build(track("v1", "Calm", "A", explicit = true), cfg, t0), CandSource.LIB)
        val energy = cand("v2", "Rush", "B", labels = listOf(TagLabel("Energize", TagSource.MOOD_PL)))
        val ok = cand("v3", "Dream", "C", labels = listOf(TagLabel("Sleep", TagSource.MOOD_PL)))
        assertTrue(sc.activityExcluded(explicit.meta)); assertTrue(sc.activityExcluded(energy.meta)); assertFalse(sc.activityExcluded(ok.meta))
    }

    @Test fun remixLiveAndSkipClusterPenalties() {
        val p = WaveProfile(cfg)
        val remix = cand("v1", "Song (Club Remix)", "A"); val plain = cand("v2", "Song", "B")
        val (sc, session, _) = scorer(p)
        assertEquals(cfg.remixPenalty, sc.breakdown(remix).penalty, 1e-9)
        assertEquals(0.0, sc.breakdown(plain).penalty, 1e-9)
        val same = cand("v3", "Another", "Skipped Artist")
        session.skipped.addLast(SkipRecord(same.meta.tags, same.meta.artistKey, 0))
        assertEquals(cfg.skipSameArtistPenalty, sc.breakdown(same).penalty, 1e-9)
    }

    @Test fun characterChangesParams() {
        val p = WaveProfile(cfg)
        val d = scorer(p, WaveSettings(character = WaveCharacter.DISCOVER)).third
        val f = scorer(p, WaveSettings(character = WaveCharacter.FAVORITE)).third
        val pop = scorer(p, WaveSettings(character = WaveCharacter.POPULAR)).third
        val def = scorer(p, WaveSettings()).third
        assertEquals(1.0, d.noveltyTarget, 0.0); assertEquals(0.60, d.temperature, 0.0); assertEquals(25, d.artistGap)
        assertEquals(0.10, f.noveltyTarget, 0.0); assertEquals(0.25, f.temperature, 0.0); assertEquals(8, f.artistGap)
        assertEquals(0.7, pop.tagFactor, 0.0); assertEquals(0.4, pop.mix.chart, 0.0)
        assertEquals(0.35, def.noveltyTarget, 0.0)
        for (m in listOf(d.mix, f.mix, pop.mix, def.mix)) assertEquals(1.0, m.familiar + m.adjacent + m.novel + m.mood + m.new + m.chart, 1e-9)
        // «Работаю» снижает вес новизны, «В дороге» — температуру
        assertEquals(0.7, scorer(p, WaveSettings(activity = WaveActivity.WORK)).third.novFactor, 0.0)
        assertEquals(0.3, scorer(p, WaveSettings(activity = WaveActivity.ROAD)).third.temperature, 0.0)
    }

    @Test fun cosineSparse() {
        assertEquals(1.0, Tags.cosine(mapOf("a" to 1f, "b" to 2f), mapOf("a" to 2f, "b" to 4f)), 1e-9)
        assertEquals(0.0, Tags.cosine(mapOf("a" to 1f), mapOf("b" to 1f)), 1e-9)
        assertEquals(-1.0, Tags.cosine(mapOf("a" to 1f), mapOf("a" to -1f)), 1e-9)
        assertEquals(0.0, Tags.cosine(emptyMap(), mapOf("a" to 1f)), 0.0)
    }
}
