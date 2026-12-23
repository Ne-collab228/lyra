package com.volna.music

import com.volna.music.domain.AppSettings
import com.volna.music.domain.AuthState
import com.volna.music.domain.model.Account
import com.volna.music.ui.FakeAuth
import com.volna.music.ui.FakeDownloads
import com.volna.music.ui.FakePlayer
import com.volna.music.ui.FakeSettings
import com.volna.music.ui.FakeWave
import com.volna.music.ui.RecordingBus
import com.volna.music.ui.di.DemoMusicRepository
import com.volna.music.ui.navigation.UiCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AppSessionSyncTest {
    @Test fun throttleAllowsOncePerInterval() {
        val t = SyncThrottle(300_000)
        assertTrue(t.tryAcquire(1_000))
        assertFalse(t.tryAcquire(200_000))
        assertTrue(t.tryAcquire(301_000))
    }

    @Test fun releaseAllowsImmediateRetry() {
        val t = SyncThrottle(300_000)
        assertTrue(t.tryAcquire(1_000))
        t.release()
        assertTrue(t.tryAcquire(2_000))
    }

    private fun newEnv(scope: kotlinx.coroutines.test.TestScope, auth: AuthState, onboardingDone: Boolean = true): Triple<AppSession, FakeWave, UiCoordinator> {
        val wave = FakeWave()
        val settings = FakeSettings(AppSettings(onboardingDone = onboardingDone))
        val coordinator = UiCoordinator(DemoMusicRepository(), FakeDownloads(), settings, FakePlayer(), RecordingBus(), scope)
        return Triple(AppSession(wave, FakeDownloads(), coordinator, FakeAuth(auth), settings, scope), wave, coordinator)
    }

    @Test fun foregroundSyncIsThrottledAndRefreshesScreens() = runTest {
        val (session, wave, coordinator) = newEnv(this, AuthState.LoggedIn(Account("A")))
        assertTrue(session.syncOnForeground(now = 0))
        advanceUntilIdle()
        assertEquals(1, wave.imported)
        assertEquals(1, coordinator.syncTick.value)
        assertFalse(session.syncOnForeground(now = 60_000))
        advanceUntilIdle()
        assertEquals(1, wave.imported)
        assertTrue(session.syncOnForeground(now = 400_000))
        advanceUntilIdle()
        assertEquals(2, wave.imported)
    }

    @Test fun guestDoesNotSync() = runTest {
        val (session, wave, _) = newEnv(this, AuthState.Guest)
        session.syncOnForeground(now = 0)
        advanceUntilIdle()
        assertEquals(0, wave.imported)
    }

    @Test fun noForegroundSyncBeforeOnboardingIsDone() = runTest {
        val (session, wave, _) = newEnv(this, AuthState.LoggedIn(Account("A")), onboardingDone = false)
        session.syncOnForeground(now = 0)
        advanceUntilIdle()
        assertEquals(0, wave.imported)
    }

    @Test fun reloginReimportsIntoWave() = runTest {
        val wave = FakeWave()
        val settings = FakeSettings(AppSettings(onboardingDone = true))
        val coordinator = UiCoordinator(DemoMusicRepository(), FakeDownloads(), settings, FakePlayer(), RecordingBus(), backgroundScope)
        val auth = FakeAuth(AuthState.LoggedIn(Account("A")))
        com.volna.music.ui.navigation.AccountWatcher(auth, wave, settings, coordinator, backgroundScope).start()
        testScheduler.runCurrent()
        assertEquals(0, wave.imported)
        auth.login(Account("A"), "s2")
        testScheduler.runCurrent()
        assertEquals(1, wave.accountChanges)
        assertEquals(1, wave.imported)
    }

    @Test fun expiryMessageWaitsForNotice() = runTest {
        val settings = FakeSettings(AppSettings(onboardingDone = true))
        val coordinator = UiCoordinator(DemoMusicRepository(), FakeDownloads(), settings, FakePlayer(), RecordingBus(), backgroundScope)
        val auth = FakeAuth()
        val messages = mutableListOf<String>()
        backgroundScope.launch { coordinator.messages.collect { messages += it.text } }
        com.volna.music.ui.navigation.AccountWatcher(auth, FakeWave(), settings, coordinator, backgroundScope).start()
        testScheduler.runCurrent()
        auth.expire(notify = false)
        testScheduler.runCurrent()
        assertTrue(messages.isEmpty())
        auth.expire()
        testScheduler.runCurrent()
        assertEquals(1, messages.size)
    }
}
