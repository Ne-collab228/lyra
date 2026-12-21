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
internal fun rigTest(
    loggedIn: Boolean = true, online: Boolean = true, downloaded: (Catalog) -> List<Track> = { emptyList() },
    store: InMemoryWaveStore = InMemoryWaveStore(), seed: Int = 1, likedIds: (Catalog) -> List<String> = { emptyList() },
    perGenre: Int = 5, tracksPerArtist: Int = 0,
    block: suspend TestScope.(Rig) -> Unit,
) = runTest {
    val catalog = Catalog(perGenre = perGenre, tracksPerArtist = tracksPerArtist)
    val rig = Rig(backgroundScope, testScheduler, catalog, loggedIn, online, store, seed, downloaded = downloaded(catalog), likedIds = likedIds(catalog))
    block(rig)
}

internal fun Rig.artistOf(t: Track) = catalog.byId.getValue(t.videoId).artist
internal fun Rig.genreOf(t: Track) = artistOf(t).genre

/** Играем n треков, каждый дослушиваем; возвращает сыгранные. */
internal suspend fun Rig.play(n: Int, react: suspend (Track) -> Unit = { completed(it) }): List<Track> {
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

/** Лайки пользователя в двух жанрах (свежие первыми). */
internal fun likesIn(c: Catalog, vararg genres: String, n: Int = 30): List<String> =
    c.tracks.filter { it.artist.genre in genres }.shuffled(kotlin.random.Random(5)).take(n).map { it.track.videoId }

class EngineBasicsTest {
    @Test fun startReturnsTracksAndBuildsBuffer() = rigTest { rig ->
        val first = rig.engine.start(WaveSeed.MyWave, WaveSettings())
        assertTrue(first.isNotEmpty())
        runCurrent()
        val st = rig.engine.state.value
        assertTrue(st.active); assertFalse(st.loading); assertNull(st.error)
        assertTrue("очередь должна быть заполнена", st.upcoming.size >= 5)
        assertTrue("буфер кандидатов ≥ 25, а есть ${rig.engine.bufferSize()}", rig.engine.bufferSize() >= 25)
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

    @Test fun startDoesNotWaitForASlowStream() = rigTest(likedIds = { likesIn(it, "rock", "jazz") }) { rig ->
        rig.engine.importFromAccount()
        rig.music.slowRadio = setOf("RDAMPLLM")
        val t0 = testScheduler.currentTime
        val first = rig.engine.start(WaveSeed.MyWave, WaveSettings())
        val took = testScheduler.currentTime - t0
        assertTrue(first.isNotEmpty())
        assertTrue("старт ждал медленный поток $took мс", took <= WaveConfig().radio.startWaitMs)
    }

    @Test fun diagnosticsShowActiveStreams() = rigTest(likedIds = { likesIn(it, "rock", "jazz") }) { rig ->
        rig.engine.importFromAccount()
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        rig.play(10)
        val snap = rig.diag.snapshot.value
        assertTrue("пополнений: ${snap.refillCount}", snap.refillCount > 0)
        assertTrue("потоки в диагностике: ${snap.sources.map { it.name }}", snap.sources.any { it.name.contains("Мне нравится") } && snap.sources.any { it.name.startsWith("лайк:") })
        assertTrue(snap.slots.total >= 10)
    }
}

class EngineDiversityTest {
    private fun minGap(seq: List<String>): Int {
        var min = Int.MAX_VALUE
        val last = HashMap<String, Int>()
        for ((i, a) in seq.withIndex()) { last[a]?.let { min = minOf(min, i - it) }; last[a] = i }
        return min
    }

    @Test fun sameArtistNotMoreOftenThanOncePer8Tracks() = rigTest(likedIds = { likesIn(it, "rock", "pop") }) { rig ->
        rig.engine.importFromAccount()
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        val played = rig.play(150)
        val gap = minGap(played.map { rig.artistOf(it).id })
        assertTrue("мин. расстояние между треками артиста $gap < 8", gap >= 8)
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

    @Test fun likedShareIsCappedInDefaultMode() = rigTest(likedIds = { likesIn(it, "rock", "pop", n = 60) }) { rig ->
        rig.engine.importFromAccount()
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        val played = rig.play(60)
        val liked = rig.music.likedIds.toHashSet()
        val share = played.count { it.videoId in liked } / 60.0
        assertTrue("лайков в «Обычной» ${share}", share <= 0.35)
        // и не 15 лайков подряд на старте
        assertTrue("лайки в начале: ${played.take(10).count { it.videoId in liked }}", played.take(10).count { it.videoId in liked } <= 4)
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

class EngineRadioTest {
    private fun Rig.kindsOfSequence(): List<StreamKind?> = engine.sequenceForTest().map { StreamKind.ofKey(it.seedKey) }

    @Test fun favoriteModeIsBuiltFromLikedPlaylistRadioAndLikedTrackRadios() = rigTest(likedIds = { likesIn(it, "electronic", "hiphop", n = 40) }) { rig ->
        rig.engine.importFromAccount()
        rig.engine.start(WaveSeed.MyWave, WaveSettings(character = WaveCharacter.FAVORITE))
        rig.play(50)
        assertTrue("радио плейлиста «Мне нравится» запрошено", (rig.music.radioCalls["RDAMPLLM"] ?: 0) >= 1)
        val kinds = rig.kindsOfSequence()
        val core = kinds.count { it == StreamKind.LIKED_MIX || it == StreamKind.LIKED || it == StreamKind.LIBRARY } / kinds.size.toDouble()
        assertTrue("«Любимое»: из радио лайков/лайков ${"%.2f".format(core)}; виды ${kinds.groupingBy { it }.eachCount()}", core >= 0.7)
        assertTrue("радио «Мне нравится» — заметная часть: ${kinds.count { it == StreamKind.LIKED_MIX }}", kinds.count { it == StreamKind.LIKED_MIX } >= 8)
        // и стиль — тот, что лайкали
        val inStyle = rig.engine.sequenceForTest().count { rig.catalog.byId.getValue(it.videoId).artist.genre in setOf("electronic", "hiphop") } / 50.0
        assertTrue("«Любимое» в стиле лайков: $inStyle", inStyle >= 0.7)
    }

    @Test fun completedTrackOpensItsRadio() = rigTest(likedIds = { likesIn(it, "rock") }) { rig ->
        rig.engine.importFromAccount()
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        val t = rig.engine.next(1).first(); rig.started(t); rig.completed(t)
        runCurrent()
        val keys = rig.engine.streamsForTest().map { it.key }
        assertTrue("после дослушивания есть радио трека: $keys", keys.any { it == "rec:${t.videoId}" || it == "lik:${t.videoId}" })
    }

    @Test fun likeGivesItsRadioTheNextPicks() = rigTest(likedIds = { likesIn(it, "rock", "jazz") }) { rig ->
        rig.engine.importFromAccount()
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        rig.play(5)
        val t = rig.engine.next(1).first(); rig.started(t)
        rig.liked(t)
        runCurrent()
        val head = rig.engine.queueForTest().take(2)
        assertTrue("после лайка в начале очереди — радио лайкнутого: ${head.map { it.seedKey }}", head.any { it.seedKey == "lik:${t.videoId}" })
        assertTrue(rig.engine.profile.trackAffinity(t.videoId, rig.clockMs[0]) > 0.4)
    }

    @Test fun earlySkipsMuteAStreamButDoNotForgetTheProfile() = rigTest(likedIds = { likesIn(it, "rock", "jazz") }) { rig ->
        rig.engine.importFromAccount()
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        val skippedArtists = HashSet<String>()
        val affBefore = rig.catalog.artists.associate { it.id to rig.engine.profile.artistAffinity(it.id, 0, rig.clockMs[0]) }
        // пропускаем подряд всё, что приходит из одного потока
        var key: String? = null
        var guard = 0
        while (guard++ < 200) {
            val t = rig.engine.next(1).firstOrNull() ?: break
            val k = rig.engine.sequenceForTest().last().seedKey
            rig.started(t)
            if (key == null && k != null && k.startsWith("lik:")) key = k
            if (k == key) { rig.skipped(t, 2_000); skippedArtists += rig.artistOf(t).id } else rig.completed(t)
            if (key != null && rig.engine.streamsForTest().firstOrNull { it.key == key }?.muted == true) break
        }
        assertNotNull(key)
        assertTrue("поток $key после серии ранних пропусков заглушён", rig.engine.streamsForTest().first { it.key == key }.muted)
        // пропуски «не туда» не стирают вкус: аффинити непропущенных артистов не падает
        for ((id, a0) in affBefore) if (id !in skippedArtists && a0 > 0.1)
            assertTrue("профиль артиста $id «забыт»", rig.engine.profile.artistAffinity(id, 0, rig.clockMs[0]) >= a0 - 0.02)
    }

    @Test fun chartsComeOnlyWhenCloseToTheContext() = rigTest(perGenre = 10, tracksPerArtist = 20, likedIds = { likesIn(it, "metal", n = 40) }) { rig ->
        val alien = rig.catalog.tracks.filter { it.artist.genre == "pop" }.sortedByDescending { it.pop }.take(12).map { it.track }
        rig.music.extraChartTracks = alien
        rig.engine.importFromAccount()
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        // слушатель металла: металл дослушивает, остальное рано пропускает
        val played = rig.play(60) { t -> if (rig.genreOf(t) == "metal") rig.completed(t) else rig.skipped(t, 3_000) }
        val alienIds = alien.map { it.videoId }.toHashSet()
        // из чартов/«Главной» чужое не приходит (близкое — только если оно есть в ≥2 радио того, что слушают)
        val bad = rig.engine.sequenceForTest().filter { it.videoId in alienIds && it.seedKey?.startsWith("ctx:") == true }.map { it.videoId + "@" + it.seedKey }
        assertTrue("чужие хиты из чартов: $bad", bad.size <= 1)
        assertTrue("чужих хитов всего: ${played.count { it.videoId in alienIds }}", played.count { it.videoId in alienIds } <= 3)
    }

    @Test fun popularCharacterPrefersCharts() = rigTest { rig ->
        rig.engine.start(WaveSeed.MyWave, WaveSettings(character = WaveCharacter.POPULAR))
        val played = rig.play(30)
        val top = rig.catalog.tracks.sortedByDescending { it.pop }.take(30).map { it.track.videoId }.toSet()
        assertTrue("из чарта ${played.count { it.videoId in top }}/30", played.count { it.videoId in top } >= 8)
    }
}

/** Дизлайкнутый трек не попадает в волну ни одним путём (регрессия 20.12: «запустил трек из дизлайков»). */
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

    /** Дизлайк в YouTube (не в приложении, или волна его потеряла — сброс статистики): статус приходит в выдаче радио. */
    @Test fun youtubeDislikeFromRadioResponseIsNeverPlayed() = rigTest(likedIds = { likesIn(it, "rock", "jazz") }) { rig ->
        // дизлайкнуты в аккаунте ближайшие соседи лайков — именно они первыми идут в радио
        val disliked = rig.music.likedIds.take(10).flatMap { id ->
            val v = rig.catalog.byId.getValue(id).vec
            rig.catalog.tracks.filter { it.track.videoId !in rig.music.likedIds }.sortedByDescending { cosLatent(it.vec, v) }.take(3).map { it.track.videoId }
        }.toSet()
        rig.music.dislikedIds = disliked
        rig.engine.importFromAccount()
        for (mode in listOf(WaveCharacter.DEFAULT, WaveCharacter.FAVORITE)) {
            rig.engine.start(WaveSeed.MyWave, WaveSettings(character = mode))
            val played = rig.play(60)
            assertTrue("$mode: из дизлайков YouTube сыграно ${played.filter { it.videoId in disliked }.map { it.videoId }}", played.none { it.videoId in disliked })
        }
    }

    /** Дизлайк поставлен, пока трек уже ждёт в очереди волны (статус — до подтверждения сервера). */
    @Test fun dislikeStatusPurgesQueuedTrackBeforeHandOut() = rigTest(likedIds = { likesIn(it, "rock", "jazz") }) { rig ->
        rig.engine.importFromAccount()
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        rig.play(3)
        val queued = rig.engine.queueForTest().take(3).map { it.videoId }
        assertEquals(3, queued.size)
        // статус ещё не дошёл до подписки движка: жёсткий фильтр выдачи всё равно его отсекает
        rig.likeStatuses.value = queued.associateWith { LikeStatus.DISLIKE }
        val handed = rig.engine.next(3)
        assertTrue("выдан дизлайкнутый: $handed", handed.none { it.videoId in queued })
        runCurrent()
        assertTrue(rig.engine.queueForTest().none { it.videoId in queued })
        val more = rig.play(40)
        assertTrue(more.none { it.videoId in queued })
        // и в профиле теперь бан (переживёт перезапуск)
        for (id in queued) { val t = rig.catalog.byId.getValue(id).track; assertTrue(rig.engine.profile.isTrackBanned(id, TagHeuristics.normKey(t.title, t.artistsText), rig.clockMs[0])) }
    }

    /** Буфер плеера и очередь, восстановленная после перезапуска приложения, проходят тот же фильтр. */
    @Test fun restoredQueueAndPlayerBufferAreFiltered() = runTest {
        val store = InMemoryWaveStore()
        val catalog = Catalog()
        val r1 = Rig(backgroundScope, testScheduler, catalog, store = store)
        r1.engine.start(WaveSeed.MyWave, WaveSettings())
        val played = r1.play(8)
        r1.disliked(played[2])
        runCurrent()
        // «перезапуск приложения»: новый движок на том же хранилище
        val r2 = Rig(backgroundScope, testScheduler, catalog, store = store, clockMs = r1.clockMs)
        val restored = played.drop(1)
        val ok = r2.engine.filterAllowed(restored)
        assertFalse("восстановленная очередь содержит дизлайкнутый", ok.any { it.videoId == played[2].videoId })
        assertEquals(restored.size - 1, ok.size)
        // статус YouTube (поле трека) тоже учитывается
        val ytDisliked = played[5].copy(likeStatus = LikeStatus.DISLIKE)
        assertTrue(r2.engine.filterAllowed(listOf(ytDisliked)).isEmpty())
    }

    /** «Сбросить статистику волны» не возвращает дизлайкнутое. */
    @Test fun dislikesSurviveProfileReset() = rigTest(likedIds = { likesIn(it, "rock", "jazz") }) { rig ->
        rig.engine.importFromAccount()
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        val played = rig.play(6)
        rig.disliked(played[1])
        rig.engine.resetProfile(); runCurrent()
        val m = TagHeuristics.build(played[1], WaveConfig(), 0)
        assertTrue(rig.engine.profile.isTrackBanned(played[1].videoId, m.normKey, rig.clockMs[0]))
        assertEquals(0, rig.engine.profile.trackPlays(played[0].videoId))
        val store = rig.store as InMemoryWaveStore
        runCurrent()
        assertTrue("бан сохранён в хранилище после сброса", store.loadProfile().bans.containsKey("t:${played[1].videoId}"))
    }

    /** «Любимое»: лайкнутый трек, потом дизлайкнутый, не играет из потока «мои лайки». */
    @Test fun dislikedLikedTrackLeavesTheFavoriteWave() = rigTest(likedIds = { likesIn(it, "rock", "jazz", n = 20) }) { rig ->
        rig.engine.importFromAccount()
        val victim = rig.music.likedIds.take(5)
        for (id in victim) rig.engine.handleEvent(PlaybackEvent.Disliked(rig.catalog.byId.getValue(id).track, QueueSource.Liked, rig.clockMs[0]))
        rig.engine.start(WaveSeed.MyWave, WaveSettings(character = WaveCharacter.FAVORITE))
        val played = rig.play(40)
        assertTrue(played.none { it.videoId in victim })
    }

    /** Заранее спрашиваем у YouTube статус ближайшего трека (до того как он заиграет). */
    @Test fun headOfQueueIsProbedForYoutubeStatus() = rigTest(likedIds = { likesIn(it, "rock") }) { rig ->
        rig.engine.importFromAccount()
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        val head = rig.engine.queueForTest().take(2).filter { it.meta.track.likeStatus == LikeStatus.NONE }.map { it.videoId }
        assertTrue("голова очереди $head, запрошены ${rig.probed}", head.all { it in rig.probed })
    }

    @Test fun unlikeReverts() = rigTest { rig ->
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        val t = rig.engine.next(1).first(); rig.started(t)
        rig.liked(t)
        rig.engine.handleEvent(PlaybackEvent.Unliked(t, rig.src, rig.clockMs[0]))
        assertFalse(rig.engine.profile.isLiked(t.videoId))
        assertEquals(0.0, rig.engine.profile.trackAffinity(t.videoId, rig.clockMs[0]), 1e-6)
    }

    @Test fun accidentalSkipDoesNotCountAndNotLearn() = rigTest { rig ->
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        rig.play(5)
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
        assertTrue("гость должен получить треки из чартов", first.isNotEmpty())
        runCurrent()
        assertNull(rig.engine.state.value.error)
        assertTrue((rig.music.calls["moods"] ?: 0) >= 1)
        rig.engine.importFromAccount()
        assertEquals(30, rig.play(30).size)
    }

    @Test fun networkFailureIsReportedNotThrown() = rigTest { rig ->
        rig.music.failAll = true
        val r = rig.engine.start(WaveSeed.MyWave, WaveSettings())
        assertTrue(r.isEmpty())
        val st = rig.engine.state.value
        assertNotNull(st.error); assertFalse(st.loading)
        rig.music.failAll = false
        rig.advance(11 * 60_000)
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        assertTrue(rig.engine.next(1).isNotEmpty())
    }

    @Test fun importFromAccountAppliesLikesOnce() = rigTest(likedIds = { (0 until 12).map { "t%03d".format(it * 7) } }) { rig ->
        rig.engine.importFromAccount()
        val p = rig.engine.profile
        val liked = rig.catalog.byId.getValue("t000")
        val now = rig.clockMs[0]
        assertTrue(p.isLiked("t000"))
        val aff = p.artistAffinity(liked.artist.id, 0, now)
        assertTrue("импортированный лайк даёт аффинити артисту", aff > 0.2)
        val events = p.totalEvents
        assertTrue(events >= 12)
        rig.engine.importFromAccount()
        assertEquals(events, p.totalEvents)
        assertEquals(aff, p.artistAffinity(liked.artist.id, 0, now), 1e-9)
        assertTrue(p.trackAffinity("t000", now) < Math.tanh(3.0 / 6.0))
    }

    private fun Rig.profileSnapshot(ids: Collection<String>, now: Long): List<Any> {
        val p = engine.profile
        return listOf(p.totalEvents) + ids.flatMap { id ->
            val a = catalog.byId.getValue(id).artist.id
            listOf(p.isLiked(id), p.trackPlays(id), p.artistPlays(a), p.artistAffinity(a, 0, now), p.trackAffinity(id, now))
        }
    }

    @Test fun repeatedImportOfSameDataDoesNotChangeProfile() = rigTest(likedIds = { (0 until 12).map { "t%03d".format(it * 7) } }) { rig ->
        rig.music.historyIds = (0 until 10).map { "t%03d".format(100 + it * 3) }
        val ids = rig.music.likedIds + rig.music.historyIds
        rig.engine.importFromAccount()
        val t0 = rig.clockMs[0]
        val first = rig.profileSnapshot(ids, t0)
        assertTrue(rig.engine.profile.trackPlays("t100") == 1 && rig.engine.profile.isLiked("t007"))
        for (k in 0 until 3) {
            rig.advance(5 * 60_000L)
            rig.engine.importFromAccount()
            assertEquals("повторный импорт тех же данных не меняет профиль", first, rig.profileSnapshot(ids, t0))
        }
        rig.music.historyIds = listOf("t200") + rig.music.historyIds
        rig.advance(5 * 60_000L)
        val events = rig.engine.profile.totalEvents
        rig.engine.importFromAccount()
        assertEquals(events + 1, rig.engine.profile.totalEvents)
        assertEquals(1, rig.engine.profile.trackPlays("t200"))
        assertEquals(1, rig.engine.profile.trackPlays("t100"))
        val un = "t007"; val art = rig.catalog.byId.getValue(un).artist.id
        val affBefore = rig.engine.profile.trackAffinity(un, rig.clockMs[0])
        val likedOfArtist = rig.engine.profile.artistState(art)?.likedTracks ?: 0
        rig.music.likedIds = rig.music.likedIds - un
        rig.advance(5 * 60_000L)
        rig.engine.importFromAccount()
        assertFalse(rig.engine.profile.isLiked(un))
        assertTrue(rig.engine.profile.trackAffinity(un, rig.clockMs[0]) < affBefore - 0.2)
        assertEquals(likedOfArtist - 1, rig.engine.profile.artistState(art)?.likedTracks ?: 0)
        val t1 = rig.clockMs[0]
        val after = rig.profileSnapshot(ids, t1)
        rig.advance(5 * 60_000L)
        rig.engine.importFromAccount()
        assertEquals(after, rig.profileSnapshot(ids, t1))
    }

    @Test fun importIsCheapAndDoesNotTouchQueue() = rigTest(likedIds = { (0 until 30).map { "t%03d".format(it * 5) } }) { rig ->
        rig.music.likedPageSize = 10
        rig.engine.importFromAccount()
        assertTrue(rig.engine.profile.isLiked("t145"))
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        rig.engine.next(1); runCurrent()
        val queue = rig.engine.queueForTest().map { it.videoId }
        val calls = rig.music.calls["liked"] ?: 0
        rig.advance(5 * 60_000L)
        rig.engine.importFromAccount(); runCurrent()
        assertEquals("частая синхронизация читает только первую страницу лайков", calls + 1, rig.music.calls["liked"] ?: 0)
        assertEquals("импорт не трогает текущую очередь волны", queue, rig.engine.queueForTest().map { it.videoId })
        rig.engine.importFromAccount()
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
        assertTrue(store.loadCandidates(0).isNotEmpty())
        // списки радио сохранены: поток лайка второго движка поднимается без сети
        assertTrue(store.loadRadioEdges(0).keys.any { it.startsWith("lik:") || it.startsWith("rec:") })
    }
}

class EngineOfflineTest {
    @Test fun offlineWaveUsesOnlyDownloadedTracksThenReturnsOnline() = rigTest(online = false, downloaded = { c -> c.tracks.filter { it.artist.id in setOf("UC0_0", "UC0_1", "UC1_0", "UC1_1", "UC4_0", "UC4_1") }.map { it.track } }) { rig ->
        val dl = rig.downloads.tracks.map { it.videoId }.toSet()
        assertTrue(dl.size >= 10)
        val first = rig.engine.start(WaveSeed.MyWave, WaveSettings())
        assertTrue(first.isNotEmpty())
        assertTrue(rig.engine.state.value.offline)
        val played = first + rig.play(15)
        assertTrue("офлайн-волна должна играть только скачанное", played.all { it.videoId in dl })
        assertEquals("никаких сетевых вызовов офлайн", 0, rig.music.calls.values.sum())
        rig.network.isOnline.value = true
        runCurrent(); rig.scheduler.advanceTimeBy(WaveEngineImpl.NET_DEBOUNCE_MS + 100); runCurrent()
        assertFalse(rig.engine.state.value.offline)
        val more = rig.play(40)
        assertTrue("после возврата сети появляются треки не из загрузок", more.any { it.videoId !in dl })
        rig.network.isOnline.value = false
        runCurrent(); rig.scheduler.advanceTimeBy(WaveEngineImpl.NET_DEBOUNCE_MS + 100); runCurrent()
        assertTrue(rig.engine.state.value.offline)
        assertTrue(rig.engine.state.value.upcoming.all { it.videoId in dl })
    }

    @Test fun briefNetworkFlipDoesNotResetWave() = rigTest { rig ->
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        runCurrent()
        val streamsBefore = rig.engine.streamsForTest().map { it.key }
        val callsBefore = rig.music.calls.values.sum()
        rig.network.isOnline.value = false
        runCurrent(); rig.scheduler.advanceTimeBy(1_500); runCurrent()
        rig.network.isOnline.value = true
        runCurrent(); rig.scheduler.advanceTimeBy(WaveEngineImpl.NET_DEBOUNCE_MS + 100); runCurrent()
        assertFalse(rig.engine.state.value.offline)
        assertEquals("потоки не сброшены", streamsBefore, rig.engine.streamsForTest().map { it.key })
        assertEquals("лишних запросов нет", callsBefore, rig.music.calls.values.sum())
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
        assertTrue("русский: ${ru.count { ruTrack(rig, it) }}/20", ru.size >= 15 && ru.all { ruTrack(rig, it) })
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
    }

    @Test fun shakeResetsFeedbackAndExplores() = rigTest(likedIds = { likesIn(it, "rock", "jazz", n = 40) }) { rig ->
        rig.engine.importFromAccount()
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        rig.play(10) { rig.skipped(it, 15_000) }
        val before = rig.engine.state.value.upcoming.map { it.videoId }
        val streamsBefore = rig.engine.streamsForTest().size
        rig.engine.shake(); runCurrent()
        val s = rig.engine.sessionForTest!!
        assertEquals(0, s.skipStreak)
        assertTrue(s.exploreLeft > 0)
        assertTrue(rig.engine.streamsForTest().filter { !it.muted }.all { it.bad == 0.0 })
        assertTrue(rig.engine.streamsForTest().size >= streamsBefore)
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
