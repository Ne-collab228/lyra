package com.volna.music.wave

import com.volna.music.domain.*
import com.volna.music.domain.model.*
import com.volna.music.wave.store.InMemoryWaveStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

/** Импорт из аккаунта: ошибки сети, устаревший снимок, сброс профиля, пустой ответ. */
@OptIn(ExperimentalCoroutinesApi::class)
class ImportRobustnessTest {
    private class Env(scope: kotlinx.coroutines.CoroutineScope, likedIds: List<String>) {
        val catalog = Catalog()
        val clock = longArrayOf(1_800_000_000_000L)
        val real = FakeMusicRepository(catalog, likedIds = likedIds, historyIds = emptyList())
        var failLiked = false
        var failHistory = false
        var emptyLiked = false
        var likedGate: CompletableDeferred<Unit>? = null
        val music = object : MusicRepository by real {
            override suspend fun likedSongs(continuation: String?): Page<Track> {
                if (failLiked) throw IOException("offline")
                val page = real.likedSongs(continuation)
                likedGate?.await()
                return if (emptyLiked) Page(emptyList()) else page
            }
            override suspend fun history(): List<Section> {
                if (failHistory) throw IOException("offline")
                return real.history()
            }
            override suspend fun libraryArtists(): List<ArtistSummary> {
                if (failHistory) throw IOException("offline")
                return real.libraryArtists()
            }
        }
        val bus = PlaybackEventBusImpl()
        val engine = WaveEngineImpl(music, FakeDownloads(), FakeNetwork(), bus, InMemoryWaveStore(), WaveConfig(), scope, { clock[0] }, kotlin.random.Random(1), cpuContext = kotlin.coroutines.EmptyCoroutineContext)
    }

    private fun envTest(liked: List<String> = (0 until 8).map { "t%03d".format(it * 7) }, block: suspend TestScope.(Env) -> Unit) = runTest {
        block(Env(backgroundScope, liked))
    }

    @Test fun totalNetworkFailureThrowsAndDoesNotThrottleOrMarkFullSync() = envTest { e ->
        e.failLiked = true; e.failHistory = true
        try { e.engine.importFromAccount(); fail("ожидали исключение") } catch (_: IOException) {}
        // сеть вернулась — следующая попытка не упирается ни в троттлинг, ни в «полная сверка уже была»
        e.failLiked = false; e.failHistory = false
        e.engine.importFromAccount()
        assertTrue(e.engine.profile.isLiked("t000"))
        assertTrue((e.real.calls["libArtists"] ?: 0) >= 1)
    }

    @Test fun partialFailureDoesNotMarkFullLikesSync() = envTest { e ->
        e.failLiked = true            // история/библиотека загрузились, лайки — нет
        e.engine.importFromAccount()  // частичный успех — без исключения
        assertFalse(e.engine.profile.isLiked("t000"))
        e.failLiked = false
        e.clock[0] += 6 * 60_000L     // вне троттлинга 5 минут, но внутри окна полной сверки (6 ч)
        e.engine.importFromAccount()
        assertTrue("лайки догружены, хотя 6 ч не прошло", e.engine.profile.isLiked("t000"))
    }

    @Test fun emptyResponseDoesNotRemoveLikes() = envTest { e ->
        e.engine.importFromAccount()
        assertTrue(e.engine.profile.isLiked("t007"))
        e.emptyLiked = true
        e.clock[0] += 6 * 60_000L
        e.engine.importFromAccount()
        assertTrue("пустой ответ не снимает лайки массово", e.engine.profile.isLiked("t007"))
    }

    @Test fun likeRemovedLocallyDuringRequestIsNotResurrected() = envTest { e ->
        e.likedGate = CompletableDeferred()
        val job = async { e.engine.importFromAccount() }
        runCurrent()                       // запрос лайков «в полёте» (в снимке t000 лайкнут)
        val t = e.catalog.byId.getValue("t000").track
        e.engine.handleEvent(PlaybackEvent.Unliked(t, QueueSource.Other, e.clock[0]))
        runCurrent()
        e.likedGate!!.complete(Unit)
        job.await()
        assertFalse("устаревший снимок не возвращает лайк", e.engine.profile.isLiked("t000"))
        assertTrue(e.engine.profile.isLiked("t007"))
    }

    @Test fun resetProfileDuringImportDiscardsOldResult() = envTest { e ->
        e.likedGate = CompletableDeferred()
        val job = async { e.engine.importFromAccount() }
        runCurrent()
        e.engine.resetProfile()
        e.likedGate!!.complete(Unit)
        job.await()
        assertFalse(e.engine.profile.isLiked("t000"))
        assertEquals(0, e.engine.profile.totalEvents)
        // после сброса импорт снова разрешён (маркеры не пережили сброс)
        e.likedGate = null
        e.engine.importFromAccount()
        assertTrue(e.engine.profile.isLiked("t000"))
    }
}
