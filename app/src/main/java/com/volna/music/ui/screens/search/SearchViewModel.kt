package com.volna.music.ui.screens.search

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.volna.music.data.settings.SearchHistoryStore
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.PlayerController
import com.volna.music.domain.QueueSource
import com.volna.music.domain.model.MoodCategory
import com.volna.music.domain.model.SearchFilter
import com.volna.music.domain.model.Section
import com.volna.music.domain.model.Track
import com.volna.music.ui.components.Load
import com.volna.music.ui.components.userMessage
import com.volna.music.ui.navigation.Route
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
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

/** Что показано по ссылке YouTube. */
@Immutable
sealed interface LinkUi {
    data object LoadingVideo : LinkUi
    data class Video(val track: Track) : LinkUi
    data class Playlist(val id: String) : LinkUi
    data class Channel(val id: String) : LinkUi
    data class Failed(val message: String) : LinkUi
}

@Immutable
data class SearchUi(
    val query: String = "",
    /** Запрос, для которого показаны результаты (null — режим набора/ожидания). */
    val submitted: String? = null,
    val filter: SearchFilter = SearchFilter.ALL,
    val suggestions: List<String> = emptyList(),
    val history: List<String> = emptyList(),
    val results: Load<List<Section>> = Load.Loading,
    val moods: Load<List<MoodCategory>> = Load.Loading,
    val link: LinkUi? = null,
)

@OptIn(FlowPreview::class)
@HiltViewModel
class SearchViewModel @Inject constructor(
    private val music: MusicRepository,
    private val historyStore: SearchHistoryStore,
    private val player: PlayerController,
) : ViewModel() {

    private val state = MutableStateFlow(SearchUi())
    private var searchJob: Job? = null
    private var linkJob: Job? = null

    val ui: StateFlow<SearchUi> = combine(state, historyStore.queries) { s, h -> s.copy(history = h) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SearchUi())

    init {
        loadMoods()
        viewModelScope.launch {
            state.map { it.query }.distinctUntilChanged().debounce(SUGGEST_DEBOUNCE_MS).collect { q ->
                if (q.isBlank() || state.value.submitted == q || YoutubeLinks.parse(q) != null) {
                    state.update { it.copy(suggestions = emptyList()) }
                } else {
                    val list = runCatching { music.searchSuggestions(q.trim()) }.getOrDefault(emptyList())
                    if (state.value.query == q) state.update { it.copy(suggestions = list) }
                }
            }
        }
    }

    fun loadMoods() {
        state.update { it.copy(moods = Load.Loading) }
        viewModelScope.launch {
            val r = runCatching { music.moodsAndGenres() }
            state.update { s ->
                s.copy(moods = r.fold({ Load.Ready(it) }, { Load.Error(it.userMessage()) }))
            }
        }
    }

    fun onQueryChange(q: String) {
        val link = YoutubeLinks.parse(q)
        state.update { it.copy(query = q, submitted = null, link = if (link == null) null else it.link) }
        if (link != null) resolveLink(link) else linkJob?.cancel()
        if (q.isBlank()) { searchJob?.cancel(); state.update { it.copy(suggestions = emptyList(), link = null) } }
    }

    private fun resolveLink(link: YoutubeLink) {
        linkJob?.cancel()
        when (link) {
            is YoutubeLink.Playlist -> state.update { it.copy(link = LinkUi.Playlist(link.listId)) }
            is YoutubeLink.Channel -> state.update { it.copy(link = LinkUi.Channel(link.channelId)) }
            is YoutubeLink.Video -> {
                state.update { it.copy(link = LinkUi.LoadingVideo) }
                linkJob = viewModelScope.launch {
                    val r = runCatching { music.track(link.videoId) }
                    state.update { s ->
                        s.copy(link = r.fold({ LinkUi.Video(it) }, { LinkUi.Failed(it.userMessage()) }))
                    }
                }
            }
        }
    }

    fun submit(raw: String = state.value.query) {
        val q = raw.trim()
        if (q.isEmpty()) return
        if (YoutubeLinks.parse(q) != null) { state.update { it.copy(query = q) }; return }
        state.update { it.copy(query = q, submitted = q, suggestions = emptyList(), results = Load.Loading) }
        viewModelScope.launch { historyStore.add(q) }
        runSearch()
    }

    fun setFilter(f: SearchFilter) {
        if (state.value.filter == f) return
        state.update { it.copy(filter = f, results = Load.Loading) }
        if (state.value.submitted != null) runSearch()
    }

    fun retry() = if (state.value.submitted != null) { state.update { it.copy(results = Load.Loading) }; runSearch() } else loadMoods()

    private fun runSearch() {
        searchJob?.cancel()
        val q = state.value.submitted ?: return
        val f = state.value.filter
        searchJob = viewModelScope.launch {
            val r = runCatching { music.search(q, f) }
            state.update { s ->
                if (s.submitted != q || s.filter != f) s
                else s.copy(
                    results = r.fold(
                        { res -> if (res.sections.all { it.items.isEmpty() }) Load.Error("Ничего не нашлось по запросу «$q»") else Load.Ready(res.sections) },
                        { Load.Error(it.userMessage()) },
                    ),
                )
            }
        }
    }

    fun clear() {
        searchJob?.cancel(); linkJob?.cancel()
        state.update { it.copy(query = "", submitted = null, suggestions = emptyList(), link = null) }
    }

    fun removeHistory(q: String) { viewModelScope.launch { historyStore.remove(q) } }
    fun clearHistory() { viewModelScope.launch { historyStore.clear() } }

    fun playLinked(track: Track) = player.playQueue(listOf(track), 0, QueueSource.Search)

    fun routeFor(link: LinkUi): Route? = when (link) {
        is LinkUi.Playlist -> Route.Playlist(link.id)
        is LinkUi.Channel -> Route.Artist(link.id)
        else -> null
    }

    companion object { const val SUGGEST_DEBOUNCE_MS = 250L }
}
