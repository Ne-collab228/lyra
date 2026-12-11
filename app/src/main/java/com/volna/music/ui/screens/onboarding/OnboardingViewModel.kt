package com.volna.music.ui.screens.onboarding

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.volna.music.di.AppScope
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.SettingsRepository
import com.volna.music.domain.WaveEngine
import com.volna.music.domain.model.ArtistSummary
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.SearchFilter
import com.volna.music.ui.components.Load
import com.volna.music.ui.components.userMessage
import com.volna.music.ui.navigation.UiCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@Immutable
data class OnboardingUi(
    val artists: Load<List<ArtistSummary>> = Load.Loading,
    val selected: List<ArtistSummary> = emptyList(),
    val query: String = "",
    val searchResults: List<ArtistSummary>? = null,
    val loggedIn: Boolean = false,
    val importOffer: Boolean = false,
    val saving: Boolean = false,
    val finished: Boolean = false,
) {
    val canContinue: Boolean get() = selected.size >= OnboardingViewModel.MIN_ARTISTS
    val shown: List<ArtistSummary> get() = searchResults ?: (artists as? Load.Ready)?.data.orEmpty()
}

@OptIn(FlowPreview::class)
@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val music: MusicRepository,
    private val wave: WaveEngine,
    private val settings: SettingsRepository,
    private val coordinator: UiCoordinator,
    auth: AuthRepository,
    @AppScope private val appScope: CoroutineScope,
) : ViewModel() {

    private val data = MutableStateFlow(OnboardingUi())

    val ui: StateFlow<OnboardingUi> = combine(data, auth.state) { d, a -> d.copy(loggedIn = a is AuthState.LoggedIn) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), OnboardingUi())

    init {
        load()
        viewModelScope.launch {
            data.map { it.query }.distinctUntilChanged().debounce(300).collect { q ->
                if (q.isBlank()) { data.update { it.copy(searchResults = null) }; return@collect }
                val found = runCatching { music.search(q.trim(), SearchFilter.ARTISTS) }.getOrNull()
                    ?.sections?.flatMap { it.items }?.mapNotNull { (it as? BrowseItem.ArtistItem)?.artist }.orEmpty()
                if (data.value.query == q) data.update { it.copy(searchResults = found) }
            }
        }
    }

    fun load() {
        data.update { it.copy(artists = Load.Loading) }
        viewModelScope.launch {
            val r = runCatching {
                coroutineScope {
                    val charts = async { runCatching { music.charts() }.getOrDefault(emptyList()) }
                    val home = async { runCatching { music.home().items }.getOrDefault(emptyList()) }
                    (charts.await() + home.await()).flatMap { it.items }
                        .mapNotNull { (it as? BrowseItem.ArtistItem)?.artist }.distinctBy { it.id }
                }
            }
            data.update { s ->
                s.copy(artists = r.fold(
                    { if (it.isEmpty()) Load.Error("Не нашли артистов для выбора. Воспользуйтесь поиском.") else Load.Ready(it) },
                    { Load.Error(it.userMessage()) },
                ))
            }
        }
    }

    fun onQuery(q: String) = data.update { it.copy(query = q) }

    fun toggle(artist: ArtistSummary) = data.update { s ->
        val has = s.selected.any { it.id == artist.id }
        s.copy(selected = if (has) s.selected.filterNot { it.id == artist.id } else s.selected + artist)
    }

    /** «Продолжить»: для вошедшего — сначала предложить импорт, для гостя — сразу сохранить. */
    fun next() {
        val s = ui.value
        if (!s.canContinue || s.saving) return
        if (s.loggedIn) data.update { it.copy(importOffer = true) } else finish(import = false)
    }

    fun dismissOffer() = data.update { it.copy(importOffer = false) }

    fun finish(import: Boolean) {
        val picked = ui.value.selected
        data.update { it.copy(saving = true, importOffer = false) }
        viewModelScope.launch {
            runCatching { wave.setFavoriteArtists(picked) }
            if (import) {
                coordinator.message("Импортируем лайки и историю из YouTube Music…")
                appScope.launch { runCatching { wave.importFromAccount() }.onFailure { coordinator.message("Импорт не удался: ${it.userMessage()}") } }
            }
            settings.update { it.copy(onboardingDone = true) }
            data.update { it.copy(saving = false, finished = true) }
        }
    }

    fun skip() {
        viewModelScope.launch {
            settings.update { it.copy(onboardingDone = true) }
            data.update { it.copy(finished = true) }
        }
    }

    companion object { const val MIN_ARTISTS = 5 }
}
