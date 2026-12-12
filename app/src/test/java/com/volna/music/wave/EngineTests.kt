package com.volna.music.wave

import com.volna.music.domain.*
import com.volna.music.domain.model.*
import com.volna.music.wave.core.*
import com.volna.music.wave.store.InMemoryWaveStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
private fun rigTest(
    loggedIn: Boolean = true, online: Boolean = true, downloaded: (Catalog) -> List<Track> = { emptyList() },
    store: InMemoryWaveStore = InMemoryWaveStore(), seed: Int = 1, likedIds: List<String> = emptyList(),
    perGenre: Int = 5,
    block: suspend TestScope.(Rig) -> Unit,
) = runTest {
    val catalog = Catalog(perGenre = perGenre)
    val rig = Rig(backgroundScope, testScheduler, catalog, loggedIn, online, store, seed, downloaded = downloaded(catalog), likedIds = likedIds)
    block(rig)
}

private fun Rig.artistOf(t: Track) = catalog.byId.getValue(t.videoId).artist
private fun Rig.genreOf(t: Track) = artistOf(t).genre

/** Играем n треков, каждый дослушиваем; возвращает сыгранные. */
private suspend fun Rig.play(n: Int, react: suspend (Track) -> Unit = { completed(it) }): List<Track> {
    val out = ArrayList<Track>()
    repeat(n) {
        val t = engine.next(1).firstOrNull() ?: return out
        settle()
        started(t)
        react(t)
        out += t
    }
    return out
}

class EngineBasicsTest {
    @Test fun startReturnsTracksAndBuildsBuffer() = rigTest { rig ->
        val first = rig.engine.start(WaveSeed.MyWave, WaveSettings())
        assertTrue(first.isNotEmpty())
        runCurrent()
        val st = rig.engine.state.value
        assertTrue(st.active); assertFalse(st.loading); assertNull(st.error)
        assertTrue("очередь должна быть заполнена", st.upcoming.size >= 5)
        assertTrue("буфер кандидатов ≥ 40, а есть ${rig.engine.bufferSize()}", rig.engine.bufferSize() >= 40)
    }

    @Test fun nextNeverRepeatsTracksAndKeepsGoing() = rigTest { rig ->
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        val played = rig.play(120)
        assertEquals(120, played.size)
        assertEquals("повторы треков", played.size, played.map { it.videoId }.toSet().size)
        assertEquals("повторы разных версий", played.size, played.map { TagHeuristics.normKey(it.title, it.artistsText) }.toSet().size)
    }

    @Test fun stateReflectsPlayedAndUpcoming() = rigTest { rig ->
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        val played = rig.play(3)
        val st = rig.engine.state.value
        assertEquals(played.map { it.videoId }, st.played.map { it.videoId })
        assertTrue(st.upcoming.none { u -> played.any { it.videoId == u.videoId } })
        rig.engine.stop(); runCurrent()
        assertFalse(rig.engine.state.value.active)
        assertTrue(rig.engine.next(1).isEmpty())
    }

    @Test fun busEventsReachEngine() = rigTest { rig ->
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        runCurrent()
        val t = rig.engine.next(1).first()
        rig.bus.emit(PlaybackEvent.Started(t, rig.src, rig.clockMs[0]))
        rig.bus.emit(PlaybackEvent.Liked(t, rig.src, rig.clockMs[0]))
        runCurrent()
        assertTrue(rig.engine.profile.isLiked(t.videoId))
        assertEquals(1, rig.engine.profile.trackPlays(t.videoId))
        assertTrue(rig.engine.profile.totalEvents >= 1)
    }
}

class EngineDiversityTest {
    private fun minGap(seq: List<String>): Int {
        var min = Int.MAX_VALUE
        val last = HashMap<String, Int>()
        for ((i, a) in seq.withIndex()) { last[a]?.let { min = minOf(min, i - it) }; last[a] = i }
        return min
    }

    @Test fun sameArtistNotMoreOftenThanOncePer8Tracks() = rigTest { rig ->
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        val played = rig.play(150)
        val gap = minGap(played.map { rig.artistOf(it).id })
        assertTrue("мин. расстояние между треками артиста $gap < 8", gap >= 8)
        // не более 3 треков артиста в окне 30
        for (w in played.windowed(30)) assertTrue(w.groupingBy { rig.artistOf(it).id }.eachCount().values.max() <= 3)
    }

    @Test fun discoverUses25TrackArtistGap() = rigTest(perGenre = 16) { rig ->
        rig.engine.start(WaveSeed.MyWave, WaveSettings(character = WaveCharacter.DISCOVER))
        val played = rig.play(100)
        val gap = minGap(played.map { rig.artistOf(it).id })
        assertTrue("в «Незнакомом» артист не чаще раза в 25 треков, а gap=$gap, levels=${rig.engine.levelCounts.toList()}", gap >= 25)
    }

    @Test fun albumNotRepeatedWithin15Tracks() = rigTest { rig ->
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        val played = rig.play(100)
        val gap = minGap(played.map { it.album!!.id })
        assertTrue("альбом чаще раза в 15 треков: $gap", gap >= 15)
    }

    @Test fun newTracksAreLimitedInDefaultMode() = rigTest(perGenre = 12) { rig ->
        // тёплый профиль: онбординг + прослушивание
        rig.engine.setFavoriteArtists(rig.catalog.artists.take(12).map { ArtistSummary(it.id, it.name) })
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        rig.play(40)
        val before = rig.engine.sequenceForTest().size
        val lv0 = rig.engine.levelCounts.toList()
        rig.play(80)
        val seq = rig.engine.sequenceForTest().drop(before - 0)
        assertTrue(seq.size >= 70)
        // ограничение действует всегда, когда его не пришлось ослабить (level >= 2 — лимит нового снят из-за нехватки знакомых)
        val relaxed = seq.count { it.level >= 2 }
        assertTrue("ослаблений слишком много: $relaxed из ${seq.size}", relaxed <= seq.size * 0.2)
        for (w in seq.windowed(20)) {
            if (w.any { it.level >= 2 }) continue
            assertTrue("в окне 20 более 30% нового: ${w.count { it.isNew }}", w.count { it.isNew } <= 6)
        }
        var run = 0; var relaxedInRun = false
        for (i in seq) {
            if (i.isNew) { run++; relaxedInRun = relaxedInRun || i.level >= 2 } else { run = 0; relaxedInRun = false }
            assertTrue("более 2 новых подряд без ослабления ограничений", run <= 2 || relaxedInRun)
        }
    }

    @Test fun favoriteCharacterKeepsFamiliarArtistsAndLowersNovelty() = rigTest { rig ->
        val favs = rig.catalog.artists.take(10)
        rig.engine.setFavoriteArtists(favs.map { ArtistSummary(it.id, it.name) })
        rig.engine.start(WaveSeed.MyWave, WaveSettings(character = WaveCharacter.FAVORITE))
        val played = rig.play(40)
        val favShare = played.count { t -> favs.any { it.id == rig.artistOf(t).id } } / 40.0
        rig.engine.start(WaveSeed.MyWave, WaveSettings(character = WaveCharacter.DISCOVER))
        val disc = rig.play(40)
        val discFav = disc.count { t -> favs.any { it.id == rig.artistOf(t).id } } / 40.0
        assertTrue("«Любимое» $favShare должно сильнее «Незнакомого» $discFav", favShare > discFav + 0.15)
    }
}

class EngineSkipSeriesTest {
    private suspend fun warm(rig: Rig) {
        rig.engine.setFavoriteArtists(rig.catalog.artists.filter { it.genre == "rock" || it.genre == "jazz" }.map { ArtistSummary(it.id, it.name) })
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        rig.play(25)   // профиль с лайками/дослушиваниями
    }

    @Test fun singleSkipPenalizesSameArtistAndRebuilds() = rigTest { rig ->
        warm(rig)
        val t = rig.engine.next(1).first()
        rig.started(t); rig.skipped(t)
        val s = rig.engine.sessionForTest!!
        assertEquals(1, s.skipStreak)
        val artist = rig.artistOf(t).id
        assertTrue("артист пропущенного в ближайших 7 треках очереди", rig.engine.queueForTest().take(7).none { it.meta.artistKey == artist })
        assertTrue("после пропуска аффинити артиста должно быть отрицательной добавкой", rig.engine.profile.artistAffinity(artist, 0, rig.clockMs[0]) < 0.3)
    }

    @Test fun twoSkipsRemoveSimilarFromQueueAndRaiseTemperature() = rigTest { rig ->
        warm(rig)
        val a = rig.engine.next(1).first(); rig.started(a); rig.skipped(a)
        val b = rig.engine.next(1).first(); rig.started(b); rig.skipped(b)
        val s = rig.engine.sessionForTest!!
        assertEquals(2, s.skipStreak)
        assertEquals(0.1, s.temperatureBump, 1e-9)
        val skippedArtists = setOf(rig.artistOf(a).id, rig.artistOf(b).id)
        val q = rig.engine.queueForTest()
        assertTrue(q.isNotEmpty())
        assertTrue("артисты пропущенных остались в очереди", q.none { it.meta.artistKey in skippedArtists })
        for (c in q) for (sk in s.skipped) assertTrue("в очереди трек, похожий на пропущенный", Tags.cosine(c.meta.tags, sk.tags) <= 0.75)
    }

    @Test fun threeSkipsChangeDirection() = rigTest { rig ->
        warm(rig)
        val skipped = ArrayList<Track>()
        repeat(3) { val t = rig.engine.next(1).first(); rig.started(t); rig.skipped(t); skipped += t }
        val s = rig.engine.sessionForTest!!
        assertEquals(3, s.skipStreak)
        runCurrent()
        assertTrue("avoidTags пуст", s.avoidTags.isNotEmpty())
        assertTrue(s.avoidTags.values.all { it in 1..20 })
        assertNotNull("новый seed направления", s.seedKey)
        assertTrue(s.seedKey!!.startsWith("dir:"))
        assertTrue(rig.engine.queueForTest().isNotEmpty())
        // новый seed — наименее похожий на пропущенные
        val seedId = s.seedKey!!.removePrefix("dir:")
        val seedTags = rig.engine.queueForTest().firstOrNull { it.videoId == seedId }?.meta?.tags
        if (seedTags != null) for (sk in s.skipped) assertTrue(Tags.cosine(seedTags, sk.tags) < 0.3 + 1e-9)
    }

    @Test fun fiveSkipsEnterSafeModeAndCompletionLeavesIt() = rigTest { rig ->
        warm(rig)
        repeat(5) { val t = rig.engine.next(1).first(); rig.started(t); rig.skipped(t) }
        runCurrent()
        val s = rig.engine.sessionForTest!!
        assertEquals(5, s.skipStreak)
        assertTrue(s.safeModeLeft > 0)
        assertEquals(0.2, WaveParams.resolve(WaveConfig(), s, rig.engine.profile).temperature, 1e-9)
        val t = rig.engine.next(1).first(); rig.started(t); rig.completed(t)
        assertEquals(0, s.safeModeLeft); assertEquals(0, s.skipStreak)
    }

    @Test fun accidentalSkipDoesNotCountAndNotLearn() = rigTest { rig ->
        warm(rig)
        val t = rig.engine.next(1).first(); rig.started(t)
        val before = rig.engine.profile.artistAffinity(rig.artistOf(t).id, 0, rig.clockMs[0])
        rig.skipped(t, posMs = 800)
        assertEquals(0, rig.engine.sessionForTest!!.skipStreak)
        assertEquals(before, rig.engine.profile.artistAffinity(rig.artistOf(t).id, 0, rig.clockMs[0]), 1e-5)
    }

    @Test fun skippingLikedTrackIsMuchWeaker() = rigTest { rig ->
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        val a = rig.engine.next(1).first(); rig.started(a)
        val b = rig.engine.next(1).first(); rig.started(b)
        rig.liked(a)
        val affA0 = rig.engine.profile.trackAffinity(a.videoId, rig.clockMs[0])
        val affB0 = rig.engine.profile.trackAffinity(b.videoId, rig.clockMs[0])
        rig.skipped(a, 20_000); rig.skipped(b, 20_000)
        val dropA = affA0 - rig.engine.profile.trackAffinity(a.videoId, rig.clockMs[0])
        val dropB = affB0 - rig.engine.profile.trackAffinity(b.videoId, rig.clockMs[0])
        assertTrue("лайкнутый $dropA должен падать слабее обычного $dropB", dropA < dropB)
    }

    @Test fun twoEarlySkipsOfNewTracksForceFamiliarSlot() = rigTest { rig ->
        warm(rig)
        // доигрываем до двух ранних пропусков новых треков подряд
        var guard = 0
        while (guard++ < 80) {
            val t = rig.engine.next(1).first(); rig.started(t)
            val item = rig.engine.sequenceForTest().last { it.videoId == t.videoId }
            if (item.isNew) { rig.skipped(t, 5_000); if (rig.engine.sessionForTest!!.forcedFamiliar > 0 || rig.engine.queueForTest().firstOrNull()?.let { rig.engine.selector.isNew(it) } == false) break }
            else rig.completed(t)
        }
        val s = rig.engine.sessionForTest!!
        val last = rig.engine.sequenceForTest().filter { it.isNew && it.outcome != Outcome.PENDING }.takeLast(2)
        if (last.size == 2 && last.all { it.outcome == Outcome.SKIPPED }) {
            val head = rig.engine.queueForTest().first()
            assertFalse("после 2 пропусков новых слот должен быть знакомым", rig.engine.selector.isNew(head))
        }
        assertNotNull(s)
    }
}

class EngineDislikeTest {
    @Test fun dislikeBansTrackPenalizesArtistAndCleansQueue() = rigTest { rig ->
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        rig.play(10)
        val t = rig.engine.next(1).first(); rig.started(t)
        val artist = rig.artistOf(t)
        rig.disliked(t)
        val p = rig.engine.profile
        assertTrue("бан", p.isTrackBanned(t.videoId, TagHeuristics.normKey(t.title, t.artistsText), rig.clockMs[0]))
        assertTrue("аффинити артиста ${p.artistAffinity(artist.id, 0, rig.clockMs[0])}", p.artistAffinity(artist.id, 0, rig.clockMs[0]) < -0.5)
        assertTrue("очередь после дизлайка", rig.engine.queueForTest().none { it.meta.artistKey == artist.id || it.videoId == t.videoId })
        assertTrue("блокировка артиста в сессии", rig.engine.sessionForTest!!.blockedArtists.containsKey(artist.id))
        // дальше этот трек и артист (в сессии) не звучат
        val next = rig.play(40)
        assertTrue("забаненный вернулся", next.none { it.videoId == t.videoId })
        assertTrue("артист дизлайкнутого трека не должен звучать в сессии", next.none { rig.artistOf(it).id == artist.id })
    }

    @Test fun secondDislikeBansArtistForAYear() = rigTest { rig ->
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        val a = rig.catalog.artists.first()
        val tracks = rig.catalog.tracksOf(a).take(2)
        tracks.forEach { rig.engine.handleEvent(PlaybackEvent.Disliked(it.track, rig.src, rig.clockMs[0])) }
        assertTrue(rig.engine.profile.isArtistBanned(a.id, rig.clockMs[0]))
        assertTrue(rig.engine.profile.isArtistBanned(a.id, rig.clockMs[0] + 364 * DAY_MS))
        assertFalse(rig.engine.profile.isArtistBanned(a.id, rig.clockMs[0] + 366 * DAY_MS))
    }

    @Test fun dislikeOtherVersionOfSameTrackIsBannedToo() = rigTest { rig ->
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        val t = rig.engine.next(1).first()
        rig.disliked(t)
        val other = t.copy(videoId = "other_version", title = t.title + " (Official Video)")
        val m = TagHeuristics.build(other, WaveConfig(), 0)
        assertTrue(rig.engine.profile.isTrackBanned(other.videoId, m.normKey, rig.clockMs[0]))
    }

    @Test fun likeBoostsSimilarAndEnqueuesRadio() = rigTest { rig ->
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        rig.play(5)
        val t = rig.engine.next(1).first(); rig.started(t)
        rig.liked(t)
        runCurrent()
        assertTrue(rig.music.calls["radio"]!! >= 1)
        val head = rig.engine.queueForTest().take(2)
        val radio = rig.engine.graph.neighbours(t.videoId, 15).toSet()
        assertTrue("после лайка в начале очереди — треки из радио лайкнутого", head.any { it.seedKey == "like:${t.videoId}" || it.videoId in radio })
        assertTrue(rig.engine.profile.trackAffinity(t.videoId, rig.clockMs[0]) > 0.4)
    }

    @Test fun unlikeReverts() = rigTest { rig ->
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        val t = rig.engine.next(1).first(); rig.started(t)
        rig.liked(t)
        rig.engine.handleEvent(PlaybackEvent.Unliked(t, rig.src, rig.clockMs[0]))
        assertFalse(rig.engine.profile.isLiked(t.videoId))
        assertEquals(0.0, rig.engine.profile.trackAffinity(t.videoId, rig.clockMs[0]), 1e-6)
    }
}

class EngineColdStartAndAccountTest {
    @Test fun coldStartFollowsSelectedArtists() = rigTest(loggedIn = false) { rig ->
        val favs = rig.catalog.artists.filter { it.genre == "jazz" }.take(3) + rig.catalog.artists.filter { it.genre == "metal" }.take(2)
        rig.engine.setFavoriteArtists(favs.map { ArtistSummary(it.id, it.name) })
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        val first = rig.play(15)
        val favIds = favs.map { it.id }.toSet()
        val own = first.count { rig.artistOf(it).id in favIds }
        val genres = setOf("jazz", "metal")
        val genreShare = first.count { rig.genreOf(it) in genres } / 15.0
        assertTrue("треков выбранных артистов: $own из 15", own >= 4)
        assertTrue("доля выбранных жанров $genreShare", genreShare >= 0.4)
        assertTrue(rig.engine.profile.artistAffinity(favs[0].id, 0, rig.clockMs[0]) > 0.4)
    }

    @Test fun guestDegradesGracefully() = rigTest(loggedIn = false) { rig ->
        val first = rig.engine.start(WaveSeed.MyWave, WaveSettings(mood = WaveMood.CALM))
        assertTrue("гость должен получить треки из чартов/новинок", first.isNotEmpty())
        runCurrent()
        assertNull(rig.engine.state.value.error)
        assertTrue((rig.music.calls["moods"] ?: 0) >= 1)       // пытались, получили 404 — и продолжили
        rig.engine.importFromAccount()                          // NotLoggedIn — тихо
        assertEquals(30, rig.play(30).size)
    }

    @Test fun networkFailureIsReportedNotThrown() = rigTest { rig ->
        rig.music.failAll = true
        val r = rig.engine.start(WaveSeed.MyWave, WaveSettings())
        assertTrue(r.isEmpty())
        val st = rig.engine.state.value
        assertNotNull(st.error); assertFalse(st.loading)
        rig.music.failAll = false
        rig.advance(11 * 60_000)          // бэкофф источников истёк
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        assertTrue(rig.engine.next(1).isNotEmpty())
    }

    @Test fun importFromAccountAppliesLikesOnce() = rigTest(likedIds = (0 until 12).map { "t%03d".format(it * 7) }) { rig ->
        rig.engine.importFromAccount()
        val p = rig.engine.profile
        val liked = rig.catalog.byId.getValue("t000")
        val now = rig.clockMs[0]
        assertTrue(p.isLiked("t000"))
        val aff = p.artistAffinity(liked.artist.id, 0, now)
        assertTrue("импортированный лайк даёт аффинити артисту", aff > 0.2)
        val events = p.totalEvents
        assertTrue(events >= 12)
        rig.engine.importFromAccount()                 // повторно — без удвоения
        assertEquals(events, p.totalEvents)
        assertEquals(aff, p.artistAffinity(liked.artist.id, 0, now), 1e-9)
        // «лайк двухнедельной давности» слабее свежего
        assertTrue(p.trackAffinity("t000", now) < Math.tanh(3.0 / 6.0))
    }

    /** Снимок профиля по затронутым импортом трекам/артистам: события, аффинити, прослушивания, лайки. */
    private fun Rig.profileSnapshot(ids: Collection<String>, now: Long): List<Any> {
        val p = engine.profile
        return listOf(p.totalEvents) + ids.flatMap { id ->
            val a = catalog.byId.getValue(id).artist.id
            listOf(p.isLiked(id), p.trackPlays(id), p.artistPlays(a), p.artistAffinity(a, 0, now), p.trackAffinity(id, now))
        }
    }

    @Test fun repeatedImportOfSameDataDoesNotChangeProfile() = rigTest(likedIds = (0 until 12).map { "t%03d".format(it * 7) }) { rig ->
        rig.music.historyIds = (0 until 10).map { "t%03d".format(100 + it * 3) }
        val ids = rig.music.likedIds + rig.music.historyIds
        rig.engine.importFromAccount()
        val t0 = rig.clockMs[0]
        val first = rig.profileSnapshot(ids, t0)
        assertTrue(rig.engine.profile.trackPlays("t100") == 1 && rig.engine.profile.isLiked("t007"))
        for (k in 0 until 3) {
            rig.advance(5 * 60_000L)                    // «открыл приложение» снова через 5 минут — данные те же
            rig.engine.importFromAccount()
            assertEquals("повторный импорт тех же данных не меняет профиль", first, rig.profileSnapshot(ids, t0))
        }
        // в истории появилась одна новая запись сверху — начисляется только она
        rig.music.historyIds = listOf("t200") + rig.music.historyIds
        rig.advance(5 * 60_000L)
        val events = rig.engine.profile.totalEvents
        rig.engine.importFromAccount()
        assertEquals(events + 1, rig.engine.profile.totalEvents)
        assertEquals(1, rig.engine.profile.trackPlays("t200"))
        assertEquals(1, rig.engine.profile.trackPlays("t100"))
        // лайк снят в YouTube — снимается и в профиле (положительный вклад лайка уходит)
        val un = "t007"; val art = rig.catalog.byId.getValue(un).artist.id
        val affBefore = rig.engine.profile.trackAffinity(un, rig.clockMs[0])
        val likedOfArtist = rig.engine.profile.artistState(art)?.likedTracks ?: 0
        rig.music.likedIds = rig.music.likedIds - un
        rig.advance(5 * 60_000L)
        rig.engine.importFromAccount()
        assertFalse(rig.engine.profile.isLiked(un))
        assertTrue(rig.engine.profile.trackAffinity(un, rig.clockMs[0]) < affBefore - 0.2)
        assertEquals(likedOfArtist - 1, rig.engine.profile.artistState(art)?.likedTracks ?: 0)
        // и повторный импорт после снятия — тоже без изменений
        val t1 = rig.clockMs[0]
        val after = rig.profileSnapshot(ids, t1)
        rig.advance(5 * 60_000L)
        rig.engine.importFromAccount()
        assertEquals(after, rig.profileSnapshot(ids, t1))
    }

    @Test fun importIsCheapAndDoesNotTouchQueue() = rigTest(likedIds = (0 until 30).map { "t%03d".format(it * 5) }) { rig ->
        rig.music.likedPageSize = 10
        rig.engine.importFromAccount()                     // первая синхронизация — полная (3 страницы)
        assertTrue(rig.engine.profile.isLiked("t145"))
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        rig.engine.next(1); runCurrent()
        val queue = rig.engine.queueForTest().map { it.videoId }
        val calls = rig.music.calls["liked"] ?: 0
        rig.advance(5 * 60_000L)
        rig.engine.importFromAccount(); runCurrent()
        assertEquals("частая синхронизация читает только первую страницу лайков", calls + 1, rig.music.calls["liked"] ?: 0)
        assertEquals("импорт не трогает текущую очередь волны", queue, rig.engine.queueForTest().map { it.videoId })
        rig.engine.importFromAccount()                     // сразу же ещё раз — no-op без сети
        assertEquals(calls + 1, rig.music.calls["liked"] ?: 0)
    }

    @Test fun resetProfileClearsEverything() = rigTest { rig ->
        rig.engine.setFavoriteArtists(rig.catalog.artists.take(3).map { ArtistSummary(it.id, it.name) })
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        val p = rig.play(10)
        assertTrue(rig.engine.profile.totalEvents > 0)
        rig.engine.resetProfile(); runCurrent()
        assertEquals(0, rig.engine.profile.totalEvents)
        assertEquals(0.0, rig.engine.profile.artistAffinity(rig.artistOf(p[0]).id, 0, rig.clockMs[0]), 1e-9)
        assertEquals(0, rig.engine.profile.trackPlays(p[0].videoId))
        assertTrue(rig.engine.next(1).isNotEmpty())
    }

    @Test fun profilePersistsAcrossEngines() = runTest {
        val store = InMemoryWaveStore()
        val catalog = Catalog()
        val r1 = Rig(backgroundScope, testScheduler, catalog, store = store)
        r1.engine.start(WaveSeed.MyWave, WaveSettings())
        val played = r1.play(12)
        val liked = played[2]
        r1.liked(liked)
        r1.disliked(played[3])
        runCurrent()
        val artist = catalog.byId.getValue(liked.videoId).artist.id
        val aff1 = r1.engine.profile.artistAffinity(artist, 0, r1.clockMs[0])
        val r2 = Rig(backgroundScope, testScheduler, catalog, store = store, clockMs = r1.clockMs)
        r2.engine.start(WaveSeed.MyWave, WaveSettings())
        runCurrent()
        assertEquals(aff1, r2.engine.profile.artistAffinity(artist, 0, r2.clockMs[0]), 1e-9)
        assertTrue(r2.engine.profile.isLiked(liked.videoId))
        assertEquals(r1.engine.profile.totalEvents, r2.engine.profile.totalEvents)
        assertTrue(r2.engine.profile.isTrackBanned(played[3].videoId, TagHeuristics.normKey(played[3].title, played[3].artistsText), r2.clockMs[0]))
        assertTrue("события записаны", store.events.size >= 12)
        // кэш кандидатов восстановлен — второй движок стартует и без сети
        assertTrue(store.loadCandidates(0).isNotEmpty())
    }
}

class EngineOfflineTest {
    @Test fun offlineWaveUsesOnlyDownloadedTracksThenReturnsOnline() = rigTest(online = false, downloaded = { c -> c.tracks.filter { it.artist.id in setOf("UC0_0", "UC0_1", "UC1_0", "UC1_1", "UC4_0", "UC4_1") }.map { it.track } }) { rig ->
        val dl = rig.downloads.tracks.map { it.videoId }.toSet()
        assertTrue(dl.size >= 10)
        val first = rig.engine.start(WaveSeed.MyWave, WaveSettings())
        assertTrue(first.isNotEmpty())
        assertTrue(rig.engine.state.value.offline)
        val played = first + rig.play(15).also { }
        assertTrue("офлайн-волна должна играть только скачанное", played.all { it.videoId in dl })
        assertEquals("никаких сетевых вызовов офлайн", 0, rig.music.calls.values.sum())
        // сеть вернулась → волна снова из общего пула
        rig.network.isOnline.value = true
        runCurrent()
        assertFalse(rig.engine.state.value.offline)
        val more = rig.play(40)
        assertTrue("после возврата сети появляются треки не из загрузок", more.any { it.videoId !in dl })
        // и обратно
        rig.network.isOnline.value = false
        runCurrent()
        assertTrue(rig.engine.state.value.offline)
        assertTrue(rig.engine.state.value.upcoming.all { it.videoId in dl })
    }

    @Test fun offlineWithNothingDownloadedReportsError() = rigTest(online = false) { rig ->
        assertTrue(rig.engine.start(WaveSeed.MyWave, WaveSettings()).isEmpty())
        assertNotNull(rig.engine.state.value.error)
    }

    @Test fun offlineStillRespectsLanguageSetting() = rigTest(online = false, downloaded = { c -> c.tracks.filter { it.artist.genre in setOf("rock", "pop") }.map { it.track } }) { rig ->
        rig.engine.start(WaveSeed.MyWave, WaveSettings(language = WaveLanguage.RUSSIAN))
        val played = rig.play(8)
        assertTrue(played.isNotEmpty())
        assertTrue(played.all { rig.artistOf(it).ru })
    }
}

class EngineSettingsTest {
    private fun ruTrack(rig: Rig, t: Track) = rig.catalog.byId.getValue(t.videoId).artist.ru

    @Test fun languageRussianThenForeign() = rigTest { rig ->
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        rig.play(5)
        rig.engine.updateSettings(WaveSettings(language = WaveLanguage.RUSSIAN)); runCurrent()
        assertTrue(rig.engine.state.value.upcoming.isNotEmpty())
        assertTrue(rig.engine.state.value.upcoming.all { ruTrack(rig, it) })
        val ru = rig.play(20)
        assertTrue("русский: ${ru.count { ruTrack(rig, it) }}/20", ru.all { ruTrack(rig, it) })
        rig.engine.updateSettings(WaveSettings(language = WaveLanguage.FOREIGN)); runCurrent()
        val fo = rig.play(20)
        assertTrue(fo.none { ruTrack(rig, it) })
    }

    @Test fun instrumentalOnly() = rigTest { rig ->
        rig.engine.start(WaveSeed.MyWave, WaveSettings(language = WaveLanguage.INSTRUMENTAL))
        runCurrent()
        val played = rig.play(15)
        assertTrue(played.size >= 10)
        assertTrue("только «без слов»", played.all { rig.catalog.byId.getValue(it.videoId).artist.instrumental })
    }

    @Test fun moodShiftsStreamTowardsMood() = rigTest { rig ->
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        val base = rig.play(30)
        rig.engine.updateSettings(WaveSettings(mood = WaveMood.SAD)); runCurrent()
        val sad = rig.play(30)
        fun share(l: List<Track>, mood: String) = l.count { rig.catalog.byId.getValue(it.videoId).artist.mood == mood } / l.size.toDouble()
        assertTrue("доля грустного ${share(sad, "sad")} должна вырасти относительно ${share(base, "sad")}", share(sad, "sad") > share(base, "sad") + 0.15)
        assertEquals(WaveMood.SAD, rig.engine.state.value.settings.mood)
    }

    @Test fun activityWorkoutPrefersEnergeticAndSleepAvoidsIt() = rigTest { rig ->
        rig.engine.start(WaveSeed.MyWave, WaveSettings(activity = WaveActivity.WORKOUT))
        runCurrent()
        val w = rig.play(30)
        fun en(l: List<Track>) = l.count { rig.catalog.byId.getValue(it.videoId).artist.mood == "energetic" } / l.size.toDouble()
        assertTrue("тренировка: энергичных ${en(w)}", en(w) >= 0.6)
        rig.engine.updateSettings(WaveSettings(activity = WaveActivity.SLEEP)); runCurrent()
        val s = rig.play(30)
        assertTrue("засыпаю: энергичных ${en(s)}", en(s) <= 0.2)
    }

    @Test fun updateSettingsRebuildsQueueImmediately() = rigTest { rig ->
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        runCurrent()
        val before = rig.engine.state.value.upcoming.map { it.videoId }
        rig.engine.updateSettings(WaveSettings(character = WaveCharacter.POPULAR))
        val s = rig.engine.state.value
        assertEquals(WaveCharacter.POPULAR, s.settings.character)
        assertTrue(s.upcoming.isNotEmpty())
        assertNotEquals(before, s.upcoming.map { it.videoId })
        val params = WaveParams.resolve(WaveConfig(), rig.engine.sessionForTest!!, rig.engine.profile)
        assertEquals(0.35, params.temperature, 1e-9); assertEquals(0.4, params.mix.chart, 1e-9)
    }

    @Test fun popularCharacterPrefersCharts() = rigTest { rig ->
        rig.engine.start(WaveSeed.MyWave, WaveSettings(character = WaveCharacter.POPULAR))
        val played = rig.play(30)
        val top = rig.catalog.tracks.sortedByDescending { it.pop }.take(30).map { it.track.videoId }.toSet()
        assertTrue("из чарта ${played.count { it.videoId in top }}/30", played.count { it.videoId in top } >= 8)
    }

    @Test fun shakeResetsDirectionAndBoostsNovelty() = rigTest { rig ->
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        rig.play(10) { rig.skipped(it, 15_000) }
        val s = rig.engine.sessionForTest!!
        assertTrue(s.sessionVec.isNotEmpty())
        val before = rig.engine.state.value.upcoming.map { it.videoId }
        rig.engine.shake(); runCurrent()
        assertTrue(s.sessionVec.isEmpty()); assertEquals(0, s.skipStreak); assertTrue(s.skipped.isEmpty())
        assertEquals(0.2, s.noveltyBonus, 1e-9)
        assertNotEquals(before, rig.engine.state.value.upcoming.map { it.videoId })
    }
}

class EngineSeedTest {
    @Test fun trackSeedStartsWithSeedAndItsNeighbours() = rigTest { rig ->
        val seed = rig.catalog.tracks.first { it.artist.genre == "jazz" }
        val first = rig.engine.start(WaveSeed.ByTrack(seed.track), WaveSettings())
        assertEquals(seed.track.videoId, first.first().videoId)
        val more = first + rig.engine.next(8)
        val sameGenre = more.count { rig.genreOf(it) == "jazz" }
        assertTrue("волна по треку: ${sameGenre}/${more.size} из жанра seed", sameGenre >= more.size / 2)
        assertTrue(rig.engine.sessionForTest!!.seedKey!!.startsWith("trk:"))
    }

    @Test fun artistAlbumAndPlaylistSeeds() = rigTest { rig ->
        val a = rig.catalog.artists.first { it.genre == "metal" }
        val r1 = rig.engine.start(WaveSeed.ByArtist(a.id, a.name), WaveSettings())
        assertTrue(r1.isNotEmpty())
        assertTrue("первый трек — артиста", rig.artistOf(r1.first()).id == a.id || rig.genreOf(r1.first()) == "metal")
        val alb = rig.catalog.tracksOf(rig.catalog.artists.first { it.genre == "folk" }).first().track.album!!
        val r2 = rig.engine.start(WaveSeed.ByAlbum(alb.id, alb.title), WaveSettings())
        assertTrue(r2.isNotEmpty())
        val r3 = rig.engine.start(WaveSeed.ByPlaylist("PL:Chill:1", "Chill"), WaveSettings())
        assertTrue(r3.isNotEmpty())
    }
}
