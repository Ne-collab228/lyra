package com.volna.music.data.likes

import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.model.Account
import com.volna.music.domain.model.LikeStatus
import com.volna.music.domain.model.Track
import com.volna.music.ui.di.DemoMusicRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class LikeStateStoreTest {
    private var now = 1_000L
    private fun store() = LikeStateStore.forTest(clock = { now }, ratedGraceMs = 60_000)

    @Test fun resolve_prefers_store_then_track_field() {
        val s = store()
        assertEquals(LikeStatus.NONE, s.resolve(Track("a", "A")))
        assertEquals(LikeStatus.LIKE, s.resolve(Track("a", "A", likeStatus = LikeStatus.LIKE)))
        s.recordParsed("a", LikeStatus.NONE)
        assertEquals(LikeStatus.NONE, s.resolve(Track("a", "A", likeStatus = LikeStatus.LIKE)))
    }

    @Test fun liked_page_marks_like_and_full_pass_unlikes_missing() {
        val s = store()
        s.recordParsed("old", LikeStatus.LIKE)
        s.recordParsed("dis", LikeStatus.DISLIKE)
        now += 10
        val pass = s.beginLikedPass()
        now += 10
        s.applyLikedPage(pass, listOf("x", "y"))
        s.completeLikedPass(pass)
        assertEquals(LikeStatus.LIKE, s.get("x"))
        assertEquals(LikeStatus.NONE, s.get("old"))
        assertEquals(LikeStatus.DISLIKE, s.get("dis"))
        assertEquals(LikeStatus.LIKE, s.statuses.value["y"])
    }

    @Test fun empty_pass_and_rating_during_pass_are_respected() {
        val s = store()
        s.recordParsed("old", LikeStatus.LIKE)
        now += 10
        val empty = s.beginLikedPass(); s.completeLikedPass(empty)
        assertEquals(LikeStatus.LIKE, s.get("old"))
        val pass = s.beginLikedPass()
        now += 10
        s.recordRated("fresh", LikeStatus.NONE) // пользователь снял лайк уже после начала загрузки
        s.applyLikedPage(pass, listOf("fresh", "z"))
        s.completeLikedPass(pass)
        assertEquals(LikeStatus.NONE, s.get("fresh"))
    }

    @Test fun fresh_user_rating_is_not_overwritten_by_stale_parsed_status() {
        val s = store()
        s.recordRated("a", LikeStatus.LIKE)
        s.recordParsed("a", LikeStatus.NONE)
        assertEquals(LikeStatus.LIKE, s.get("a"))
        now += 61_000
        s.recordParsed("a", LikeStatus.NONE)
        assertEquals(LikeStatus.NONE, s.get("a"))
    }

    @Test fun clear_resets_everything_and_bumps_epoch() {
        val s = store()
        s.recordParsed("a", LikeStatus.LIKE); s.markRequested("a")
        val e = s.epoch
        s.clear()
        assertNull(s.get("a"))
        assertEquals(e + 1, s.epoch)
        assertEquals(true, s.markRequested("a"))
        s.recordParsed("b", LikeStatus.LIKE, ifEpoch = e) // результат прошлой эпохи
        assertNull(s.get("b"))
    }

    private class Auth(initial: AuthState) : AuthRepository {
        override val state = MutableStateFlow(initial)
        override var sessionKey: String? = null
        override suspend fun completeLogin(cookies: String) = Unit
        override suspend fun logout() = Unit
        override suspend fun availableAccounts() = emptyList<Account>()
        override suspend fun selectAccount(account: Account) = Unit
        override suspend fun authHeaders(origin: String) = emptyMap<String, String>()
        override suspend fun visitorData() = ""
    }

    @Test fun logout_and_account_switch_clear_store() = runTest {
        val auth = Auth(AuthState.LoggedIn(Account("A")))
        auth.sessionKey = "k1"
        val s = LikeStateStore(auth, backgroundScope)
        runCurrent()
        s.recordParsed("a", LikeStatus.LIKE)
        auth.sessionKey = "k2"
        auth.state.value = AuthState.LoggedIn(Account("B")) // смена аккаунта
        runCurrent()
        assertNull(s.get("a"))
        s.recordParsed("a", LikeStatus.LIKE)
        auth.state.value = AuthState.Guest // выход
        runCurrent()
        assertNull(s.get("a"))
    }

    private class Music : MusicRepository by DemoMusicRepository() {
        val calls = ArrayList<String>()
        var result: LikeStatus? = LikeStatus.LIKE
        var fail = false
        override suspend fun likeStatusOf(videoId: String): LikeStatus? {
            calls += videoId
            if (fail) throw IOException("net")
            return result
        }
    }

    @Test fun resolver_asks_once_per_unknown_track_for_logged_in_only() = runTest {
        val music = Music()
        val store = store()
        val logged = LikeStatusResolver(music, store, Auth(AuthState.LoggedIn(Account("A"))), backgroundScope)
        logged.ensure("t1"); logged.ensure("t1"); runCurrent()
        assertEquals(listOf("t1"), music.calls)
        assertEquals(LikeStatus.LIKE, store.get("t1"))
        logged.ensure("t1"); runCurrent()                     // уже известен
        store.recordParsed("t2", LikeStatus.NONE)
        logged.ensure("t2"); runCurrent()                     // известен из списка/парсинга
        assertEquals(listOf("t1"), music.calls)
        val guest = LikeStatusResolver(music, store, Auth(AuthState.Guest), backgroundScope)
        guest.ensure("t3"); runCurrent()
        assertEquals(listOf("t1"), music.calls)
    }

    @Test fun resolver_retries_after_failure_and_drops_result_after_account_change() = runTest {
        val music = Music().apply { fail = true }
        val store = store()
        val r = LikeStatusResolver(music, store, Auth(AuthState.LoggedIn(Account("A"))), backgroundScope)
        r.ensure("t1"); runCurrent()
        assertNull(store.get("t1"))
        music.fail = false
        r.ensure("t1"); runCurrent()
        assertEquals(listOf("t1", "t1"), music.calls)
        assertEquals(LikeStatus.LIKE, store.get("t1"))
        // результат, пришедший после очистки (смена аккаунта), отбрасывается
        val slow = object : MusicRepository by DemoMusicRepository() {
            override suspend fun likeStatusOf(videoId: String): LikeStatus? { store.clear(); return LikeStatus.LIKE }
        }
        LikeStatusResolver(slow, store, Auth(AuthState.LoggedIn(Account("A"))), backgroundScope).ensure("t9"); runCurrent()
        assertNull(store.get("t9"))
    }
}
