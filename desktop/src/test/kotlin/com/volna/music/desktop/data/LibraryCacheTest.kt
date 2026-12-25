package com.volna.music.desktop.data

import com.volna.music.desktop.debug.DemoMusic
import com.volna.music.desktop.di.AppContainer
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.NetworkMonitor
import com.volna.music.domain.model.Account
import com.volna.music.domain.model.BrowseEndpoint
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.LikeStatus
import com.volna.music.domain.model.Page
import com.volna.music.domain.model.PlaylistSummary
import com.volna.music.domain.model.Section
import com.volna.music.domain.model.Track
import com.volna.music.ui.components.Load
import com.volna.music.ui.navigation.UiCoordinator
import com.volna.music.ui.screens.collection.CollectionViewModel
import com.volna.music.ui.screens.collection.LikedViewModel
import com.volna.music.ui.screens.home.HomeViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

private val ME = Account("Имя Фамилия", "me@example.invalid", "@me")
private val OTHER = Account("Другой", "other@example.invalid", "@other")

class LibraryCacheTest {
    @get:Rule val tmp = TemporaryFolder()

    private class FakeAuth(account: Account? = ME) : AuthRepository {
        val st = MutableStateFlow(account?.let { AuthState.LoggedIn(it) } ?: AuthState.Guest)
        override val state: StateFlow<AuthState> get() = st
        @Volatile private var key: String? = account?.let { "1" }
        override val sessionKey: String? get() = key
        fun switch(account: Account?) {
            key = account?.let { it.name }
            st.value = account?.let { AuthState.LoggedIn(it) } ?: AuthState.Guest
        }
        override suspend fun completeLogin(cookies: String) {}
        override suspend fun logout() = switch(null)
        override suspend fun availableAccounts(): List<Account> = emptyList()
        override suspend fun selectAccount(account: Account) {}
        override suspend fun authHeaders(origin: String): Map<String, String> = emptyMap()
        override suspend fun visitorData(): String = ""
    }

    /** Сеть: отвечает [mark]-данными; пока [gate] не открыт, молчит. */
    private class Net(var mark: String = "old", sections: (() -> List<Section>)? = null) : MusicRepository by DemoMusic() {
        @Volatile var sections: () -> List<Section> = sections ?: { listOf(section("A ${this.mark}"), section("B ${this.mark}")) }
        var gate: CompletableDeferred<Unit>? = null
        var fail = false
        private suspend fun answer() {
            gate?.await()
            if (fail) throw IOException("нет сети")
        }
        override suspend fun home(continuation: String?): Page<Section> { answer(); return Page(sections(), "continuation-token") }
        override suspend fun libraryPlaylists(): List<PlaylistSummary> { answer(); return listOf(PlaylistSummary("p-$mark", "Плейлист $mark")) }
        override suspend fun likedSongs(continuation: String?): Page<Track> { answer(); return Page(listOf(Track("v-$mark", "Трек $mark", likeStatus = LikeStatus.LIKE)), "continuation-token") }
        override suspend fun rate(videoId: String, status: LikeStatus) {}
    }

    private companion object {
        fun section(title: String, subtitle: String = "под") = Section(
            title, subtitle, listOf(BrowseItem.TrackItem(Track(title, title, durationMs = 1_000)), BrowseItem.PlaylistItem(PlaylistSummary("p", "P"))),
            BrowseEndpoint("FE$title", "params"),
        )
    }

    private val auth = FakeAuth()
    private val logs = mutableListOf<String>()
    private fun dir() = File(tmp.root, "cache")
    private fun file() = File(dir(), "library.json")
    private fun cache(maxBytes: Int? = null) = if (maxBytes == null) LibraryCache(dir(), { logs += it }) else LibraryCache(dir(), { logs += it }, maxBytes)

    private suspend fun fill(net: Net = Net()) = CachingMusicRepository(net, auth, cache()).run {
        home(); libraryPlaylists(); likedSongs()
    }

    @Test(timeout = 60_000) fun screensShowLastKnownBeforeNetworkAndThenFresh() = runBlocking {
        fill()
        // свежий ответ: прежние полки переставлены и есть новая
        val net = Net("old") { listOf(section("C"), section("B old"), section("A old")) }.also { it.gate = CompletableDeferred() }
        System.setProperty("lyra.audio", "null")
        val container = AppContainer()
        try {
            val repo = CachingMusicRepository(net, auth, cache())
            container.registry.bind<AuthRepository> { auth }
            container.registry.bind<MusicRepository> { repo }
            container.registry.bind<NetworkMonitor> { object : NetworkMonitor { override val isOnline = MutableStateFlow(true); override val isWifi = MutableStateFlow(true) } }
            val home = container.registry.get<HomeViewModel>()
            val collection = container.registry.get<CollectionViewModel>()
            val liked = container.registry.get<LikedViewModel>()

            withTimeout(10_000) {
                val shown = home.ui.first { it.forYou is Load.Ready }.forYou as Load.Ready
                assertEquals(listOf("A old", "B old"), shown.data.map { it.title })
                assertEquals(section("A old"), shown.data.first())
                val c = collection.ui.first { it.playlists is Load.Ready && it.likedCount != null }
                assertEquals("Плейлист old", (c.playlists as Load.Ready).data.single().title)
                assertEquals(1, c.likedCount)
                assertEquals("v-old", liked.state.first { it.load is Load.Ready }.tracks.single().videoId)
            }

            net.mark = "new"
            net.gate!!.complete(Unit)
            withTimeout(10_000) {
                val fresh = home.ui.first { (it.forYou as? Load.Ready)?.data?.size == 3 }.forYou as Load.Ready
                assertEquals("прежние полки на своих местах, новая в конце", listOf("A old", "B old", "C"), fresh.data.map { it.title })
                collection.ui.first { (it.playlists as? Load.Ready)?.data?.single()?.id == "p-new" }
                liked.state.first { it.tracks.singleOrNull()?.videoId == "v-new" }
            }

            // любое тихое обновление: порядок полок прежний и без индикатора
            net.sections = { listOf(section("D"), section("C"), section("B new"), section("A old", "другой подзаголовок")) }
            val indicator = mutableListOf<Boolean>()
            val watching = launch(Dispatchers.Default) { home.ui.collect { indicator += it.refreshing } }
            container.registry.get<UiCoordinator>().requestRefresh()
            withTimeout(10_000) {
                val quiet = home.ui.first { (it.forYou as? Load.Ready)?.data?.size == 4 }.forYou as Load.Ready
                assertEquals(listOf("A old", "C", "D", "B new"), quiet.data.map { it.title })
                assertEquals("другой подзаголовок", quiet.data.first().subtitle)
            }
            watching.cancel()
            assertFalse(true in indicator)
            // по просьбе пользователя — порядок сервера
            home.refresh()
            withTimeout(10_000) { home.ui.first { (it.forYou as? Load.Ready)?.data?.first()?.title == "D" } }
            Unit
        } finally {
            container.close()
        }
    }

    @Test(timeout = 60_000) fun networkFailureKeepsLastKnownOnScreen() = runBlocking {
        fill()
        val net = Net("new").also { it.fail = true }
        System.setProperty("lyra.audio", "null")
        val container = AppContainer()
        try {
            val repo = CachingMusicRepository(net, auth, cache())
            container.registry.bind<AuthRepository> { auth }
            container.registry.bind<MusicRepository> { repo }
            val home = container.registry.get<HomeViewModel>()
            val collection = container.registry.get<CollectionViewModel>()
            withTimeout(10_000) {
                home.ui.first { it.forYou is Load.Ready }
                collection.ui.first { it.playlists is Load.Ready }
            }
            home.refresh()
            collection.refresh()
            Thread.sleep(500)
            assertTrue(home.ui.first().forYou is Load.Ready)
            assertEquals("p-old", (collection.ui.first().playlists as Load.Ready).data.single().id)
        } finally {
            container.close()
        }
    }

    @Test(timeout = 60_000) fun cacheBelongsToOneAccount() = runBlocking {
        fill()
        val repo = CachingMusicRepository(Net(), auth, cache())
        assertEquals(2, repo.lastHome()!!.size)
        auth.switch(OTHER)
        assertNull(repo.lastHome())
        assertFalse("чужой кэш стирается", file().exists())
        auth.switch(ME)
        assertNull(repo.lastPlaylists())
    }

    @Test(timeout = 60_000) fun signOutClearsAndAnswerInFlightIsNotSaved() = runBlocking {
        fill()
        val cache = cache()
        val net = Net("late").also { it.gate = CompletableDeferred() }
        val repo = CachingMusicRepository(net, auth, cache)
        val late = async(Dispatchers.Default) { repo.home() }
        Thread.sleep(200)
        cache.clear() // выход
        net.gate!!.complete(Unit)
        late.await()
        assertFalse(file().exists())
        assertTrue(dir().listFiles().orEmpty().isEmpty())
        assertNull(repo.lastHome())
    }

    @Test(timeout = 60_000) fun guestSavesAndShowsNothing() = runBlocking {
        auth.switch(null)
        val repo = CachingMusicRepository(Net(), auth, cache())
        repo.home()
        assertFalse(file().exists())
        assertNull(repo.lastHome())
    }

    @Test(timeout = 60_000) fun unlikedTrackLeavesLastKnownList() = runBlocking {
        fill()
        val repo = CachingMusicRepository(Net(), auth, cache())
        repo.rate("v-old", LikeStatus.NONE)
        assertEquals(emptyList<Track>(), CachingMusicRepository(Net(), auth, cache()).lastLiked())
    }

    @Test(timeout = 60_000) fun damagedOrHugeFileIsRemovedAndRewritten() = runBlocking {
        for (broken in listOf("{\"version\":1,\"owner\"", "мусор", "")) {
            dir().mkdirs()
            file().writeText(broken)
            val repo = CachingMusicRepository(Net(), auth, cache())
            assertNull(repo.lastHome())
            assertFalse(file().exists())
            assertEquals("копий с данными не остаётся", 0, dir().listFiles().orEmpty().size)
            repo.home()
            assertEquals(2, CachingMusicRepository(Net(), auth, cache()).lastHome()!!.size)
            cache().clear()
        }
    }

    @Test(timeout = 60_000) fun sizeIsLimited() = runBlocking {
        val many = Net { List(100) { section("Полка $it " + "x".repeat(200)) } }
        CachingMusicRepository(many, auth, cache(maxBytes = 8_000)).home()
        assertTrue(file().length() <= 8_000)
        assertTrue(CachingMusicRepository(Net(), auth, cache(maxBytes = 8_000)).lastHome()!!.isNotEmpty())
        cache().clear()
        CachingMusicRepository(many, auth, cache()).home()
        assertEquals("не больше двадцати полок", 20, CachingMusicRepository(Net(), auth, cache()).lastHome()!!.size)
    }

    @Test(timeout = 60_000) fun fileHoldsNoTokensOrIdentity() = runBlocking {
        fill()
        val text = file().readText()
        for (secret in listOf("continuation-token", "example.invalid", "Имя Фамилия", "@me")) assertFalse(text, secret in text)
    }
}
