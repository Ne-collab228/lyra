package com.volna.music.ui

import com.volna.music.domain.*
import com.volna.music.domain.model.*
import com.volna.music.ui.components.Load
import com.volna.music.ui.di.DemoData
import com.volna.music.ui.di.DemoMusicRepository
import com.volna.music.ui.navigation.UiCoordinator
import com.volna.music.ui.screens.home.HomeTab
import com.volna.music.ui.screens.home.HomeViewModel
import com.volna.music.ui.screens.home.WaveViewModel
import com.volna.music.ui.screens.onboarding.OnboardingViewModel
import com.volna.music.ui.screens.search.LinkUi
import com.volna.music.ui.screens.search.SearchViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewModelsTest {
    @get:Rule val main = MainDispatcherRule()

    private fun coord() = UiCoordinator(music(), FakeDownloads(), FakeSettings(), FakePlayer(), RecordingBus(), kotlinx.coroutines.MainScope())

    private fun music() = DemoMusicRepository().apply { latencyMs = 10 }

    // ───────── Home ─────────

    @Test fun homeLoadsForYouAndTrendsLazily() = runTest {
        val vm = HomeViewModel(music(), FakeAuth(), coord())
        val job = vm.ui.onEach { }.launchIn(backgroundScope)
        assertTrue(vm.ui.value.forYou is Load.Loading)
        advanceUntilIdle()
        assertTrue(vm.ui.value.forYou is Load.Ready)
        assertTrue(vm.ui.value.trends is Load.Loading)
        vm.selectTab(HomeTab.Trends)
        advanceUntilIdle()
        val t = vm.ui.value.trends as Load.Ready
        assertTrue(t.data.moods.isNotEmpty())
        assertTrue(t.data.sections.isNotEmpty())
        job.cancel()
    }

    @Test fun homeShowsErrorAndRetries() = runTest {
        var fail = true
        val repo = object : MusicRepository by music() {
            override suspend fun home(continuation: String?): Page<Section> {
                if (fail) throw java.net.UnknownHostException()
                return Page(listOf(Section("A", null, DemoData.trackItems(0, 2))))
            }
        }
        val vm = HomeViewModel(repo, FakeAuth(), coord())
        vm.ui.onEach { }.launchIn(backgroundScope)
        advanceUntilIdle()
        assertEquals("Нет соединения с сетью. Проверьте интернет и попробуйте снова", (vm.ui.value.forYou as Load.Error).message)
        fail = false
        vm.retry()
        advanceUntilIdle()
        assertTrue(vm.ui.value.forYou is Load.Ready)
    }

    @Test fun homeGreetsLoggedInUserByFirstName() = runTest {
        val vm = HomeViewModel(music(), FakeAuth(AuthState.LoggedIn(Account("Алексей Морозов"))), coord())
        vm.ui.onEach { }.launchIn(backgroundScope)
        advanceUntilIdle()
        assertEquals("Алексей", vm.ui.value.userName)
        assertFalse(vm.ui.value.isGuest)
    }

    // ───────── Волна ─────────

    private class WaveEnv(scope: TestScope) {
        val player = FakePlayer()
        val wave = FakeWave()
        val settings = FakeSettings()
        val vm = WaveViewModel(player, wave, settings, UiCoordinator(DemoMusicRepository(), FakeDownloads(), settings, player, RecordingBus(), scope))
    }

    @Test fun playPauseStartsWaveWhenIdleAndTogglesWhenActive() = runTest {
        val e = WaveEnv(this)
        e.vm.ui.onEach { }.launchIn(backgroundScope)
        e.vm.playPause()
        assertEquals("playWave", e.player.calls.single())
        advanceUntilIdle()
        assertTrue(e.vm.ui.value.active)
        e.vm.playPause()
        assertEquals("toggle", e.player.calls.last())
    }

    @Test fun settingsChangeIsSavedAtOnceAndAppliedWithDebounce() = runTest {
        val e = WaveEnv(this)
        e.vm.ui.onEach { }.launchIn(backgroundScope)
        e.player.set(PlayerState(current = Track("x", "X"), isPlaying = true, source = QueueSource.Wave(WaveSeed.MyWave)))
        e.vm.update { it.copy(activity = WaveActivity.WORK) }
        e.vm.update { it.copy(mood = WaveMood.CALM) }
        advanceTimeBy(100)
        assertEquals(WaveSettings(WaveActivity.WORK, WaveCharacter.DEFAULT, WaveMood.CALM), e.settings.settings.value.wave)
        assertTrue(e.wave.updated.isEmpty())
        advanceTimeBy(WaveViewModel.APPLY_DEBOUNCE_MS + 10)
        assertEquals(1, e.wave.updated.size)
        assertEquals(WaveMood.CALM, e.wave.updated.single().mood)
    }

    @Test fun resetClearsSettingsAndApplyRestartsWave() = runTest {
        val e = WaveEnv(this)
        e.vm.ui.onEach { }.launchIn(backgroundScope)
        e.vm.update { it.copy(language = WaveLanguage.RUSSIAN) }
        e.vm.reset()
        advanceUntilIdle()
        assertEquals(WaveSettings(), e.settings.settings.value.wave)
        e.vm.update { it.copy(character = WaveCharacter.POPULAR) }
        e.vm.applyAndListen()
        assertEquals(WaveCharacter.POPULAR, e.player.lastWave!!.second!!.character)
    }

    // ───────── Онбординг ─────────

    private class OnbEnv(scope: TestScope, auth: AuthState = AuthState.Guest) {
        val wave = FakeWave()
        val settings = FakeSettings()
        val music = DemoMusicRepository().apply { latencyMs = 10 }
        val player = FakePlayer()
        val coordinator = UiCoordinator(music, FakeDownloads(), settings, player, RecordingBus(), scope)
        val vm = OnboardingViewModel(music, wave, settings, coordinator, FakeAuth(auth), scope)
    }

    @Test fun onboardingRequiresFiveArtists() = runTest {
        val e = OnbEnv(this)
        e.vm.ui.onEach { }.launchIn(backgroundScope)
        advanceUntilIdle()
        val artists = (e.vm.ui.value.artists as Load.Ready).data
        assertTrue(artists.size >= 5)
        artists.take(4).forEach { e.vm.toggle(it) }
        assertFalse(e.vm.ui.value.canContinue)
        e.vm.next()
        assertFalse(e.settings.settings.value.onboardingDone)
        e.vm.toggle(artists[4])
        assertTrue(e.vm.ui.value.canContinue)
        e.vm.toggle(artists[4])
        assertFalse(e.vm.ui.value.canContinue)
        e.vm.toggle(artists[4])
        e.vm.next()
        advanceUntilIdle()
        assertEquals(5, e.wave.favorites.size)
        assertTrue(e.settings.settings.value.onboardingDone)
        assertTrue(e.vm.ui.value.finished)
        assertEquals(0, e.wave.imported)
    }

    @Test fun onboardingOffersImportWhenLoggedIn() = runTest {
        val e = OnbEnv(this, AuthState.LoggedIn(Account("A")))
        e.vm.ui.onEach { }.launchIn(backgroundScope)
        advanceUntilIdle()
        (e.vm.ui.value.artists as Load.Ready).data.take(5).forEach { e.vm.toggle(it) }
        e.vm.next()
        assertTrue(e.vm.ui.value.importOffer)
        assertFalse(e.settings.settings.value.onboardingDone)
        e.vm.finish(import = true)
        advanceUntilIdle()
        assertEquals(1, e.wave.imported)
        assertTrue(e.settings.settings.value.onboardingDone)
    }

    @Test fun onboardingSkipMarksDone() = runTest {
        val e = OnbEnv(this)
        e.vm.skip()
        advanceUntilIdle()
        assertTrue(e.settings.settings.value.onboardingDone)
    }

    // ───────── Поиск ─────────

    private fun searchVm() = SearchViewModel(music(), FakeHistory(), FakePlayer())

    @Test fun searchSuggestsThenSubmitsAndStoresHistory() = runTest {
        val vm = searchVm()
        vm.ui.onEach { }.launchIn(backgroundScope)
        advanceUntilIdle()
        vm.onQueryChange("lumen")
        advanceTimeBy(SearchViewModel.SUGGEST_DEBOUNCE_MS + 200)
        assertTrue(vm.ui.value.suggestions.any { it.contains("Lumen") })
        vm.submit()
        advanceUntilIdle()
        assertEquals("lumen", vm.ui.value.submitted)
        assertTrue(vm.ui.value.results is Load.Ready)
        assertEquals(listOf("lumen"), vm.ui.value.history)
        assertTrue(vm.ui.value.suggestions.isEmpty())
    }

    @Test fun searchFilterReRunsQuery() = runTest {
        val vm = searchVm()
        vm.ui.onEach { }.launchIn(backgroundScope)
        vm.onQueryChange("а")
        vm.submit()
        advanceUntilIdle()
        vm.setFilter(SearchFilter.ARTISTS)
        advanceUntilIdle()
        val sections = (vm.ui.value.results as Load.Ready).data
        assertTrue(sections.all { s -> s.items.all { it is BrowseItem.ArtistItem } })
    }

    @Test fun emptyResultsBecomeFriendlyError() = runTest {
        val vm = searchVm()
        vm.ui.onEach { }.launchIn(backgroundScope)
        vm.onQueryChange("zzzzzz")
        vm.submit()
        advanceUntilIdle()
        assertTrue((vm.ui.value.results as Load.Error).message.contains("zzzzzz"))
    }

    @Test fun youtubeLinkLoadsTrackInsteadOfSearching() = runTest {
        val vm = searchVm()
        vm.ui.onEach { }.launchIn(backgroundScope)
        vm.onQueryChange("https://youtu.be/dQw4w9WgXcQ")
        runCurrent()
        assertEquals(LinkUi.LoadingVideo, vm.ui.value.link)
        advanceUntilIdle()
        val link = vm.ui.value.link as LinkUi.Video
        assertEquals("dQw4w9WgXcQ", link.track.videoId)
        assertTrue(link.track.isVideo)
        vm.submit()
        assertEquals(null, vm.ui.value.submitted)
    }

    @Test fun clearingQueryResetsState() = runTest {
        val vm = searchVm()
        vm.ui.onEach { }.launchIn(backgroundScope)
        vm.onQueryChange("lumen"); vm.submit(); advanceUntilIdle()
        vm.clear()
        assertEquals("", vm.ui.value.query)
        assertEquals(null, vm.ui.value.submitted)
    }
}
