package com.volna.music.ui.screens.home

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.LastKnownLibrary
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.model.MoodCategory
import com.volna.music.domain.model.Section
import com.volna.music.ui.components.Load
import com.volna.music.ui.components.userMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class HomeTab(val title: String) { ForYou("Все"), Mood("Настроение"), Trends("Тренды") }

@Immutable
data class TrendsData(val moods: List<MoodCategory>, val sections: List<Section>)

@Immutable
data class HomeUi(
    val tab: HomeTab = HomeTab.ForYou,
    val forYou: Load<List<Section>> = Load.Loading,
    val trends: Load<TrendsData> = Load.Loading,
    val refreshing: Boolean = false,
    val userName: String? = null,
    val isGuest: Boolean = true,
)

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val music: MusicRepository,
    auth: AuthRepository,
    coordinator: com.volna.music.ui.navigation.UiCoordinator,
) : ViewModel() {

    private val data = MutableStateFlow(HomeUi())
    private var trendsRequested = false
    /** Растёт при смене сессии: ответы, запрошенные прежней, отбрасываются. */
    private var epoch = 0
    private val lastKnown = music as? LastKnownLibrary
    /** На экране прошлые подборки с диска, свежие ещё не пришли. */
    private var showingLastKnown = false

    val ui: StateFlow<HomeUi> = combine(data, auth.state) { d, a ->
        d.copy(
            userName = (a as? AuthState.LoggedIn)?.account?.name?.substringBefore(' '),
            isGuest = a is AuthState.Guest,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUi())

    init {
        // фоновая синхронизация с аккаунтом при входе в приложение — тихо обновляем подборки
        viewModelScope.launch { coordinator.syncTick.drop(1).collect { refresh() } }
        viewModelScope.launch {
            // восстановление входа при запуске — не смена сессии: без этого главная грузилась бы дважды
            auth.awaitRestored()
            // Вход/выход меняет рекомендации: перезагружаем главную.
            launch(start = CoroutineStart.UNDISPATCHED) {
                auth.sessionChanges.distinctUntilChanged().drop(1).collect {
                    epoch++
                    showingLastKnown = false
                    data.update { s -> s.copy(forYou = Load.Loading, trends = if (trendsRequested) Load.Loading else s.trends) }
                    showLastKnown()
                    loadForYouInternal()
                    if (trendsRequested) loadTrendsInternal()
                }
            }
            showLastKnown()
            loadForYouInternal()
        }
    }

    private suspend fun showLastKnown() {
        val started = epoch
        val sections = lastKnown?.lastHome()?.takeIf { it.isNotEmpty() } ?: return
        if (started != epoch || data.value.forYou is Load.Ready) return
        showingLastKnown = true
        data.update { it.copy(forYou = Load.Ready(sections)) }
    }

    fun selectTab(tab: HomeTab) {
        data.update { it.copy(tab = tab) }
        if (tab != HomeTab.ForYou && !trendsRequested) loadTrends()
    }

    fun refresh() {
        viewModelScope.launch {
            data.update { it.copy(refreshing = true) }
            val job1 = launch { loadForYouInternal() }
            val job2 = if (trendsRequested) launch { loadTrendsInternal() } else null
            job1.join(); job2?.join()
            data.update { it.copy(refreshing = false) }
        }
    }

    fun retry() {
        if (data.value.tab == HomeTab.ForYou) { data.update { it.copy(forYou = Load.Loading) }; loadForYou() }
        else { data.update { it.copy(trends = Load.Loading) }; loadTrends() }
    }

    private fun loadForYou() { viewModelScope.launch { loadForYouInternal() } }
    private fun loadTrends() { trendsRequested = true; viewModelScope.launch { loadTrendsInternal() } }

    private suspend fun loadForYouInternal() {
        val started = epoch
        val r = runCatching { music.home().items }
        if (started != epoch) return
        val overLastKnown = showingLastKnown
        if (r.getOrNull()?.isNotEmpty() == true) showingLastKnown = false
        data.update { s ->
            // уже показанное не заменяется ни ошибкой, ни пустым ответом
            val shown = s.forYou as? Load.Ready
            s.copy(
                forYou = r.fold(
                    {
                        if (it.isEmpty()) shown ?: Load.Error("Пока нет подборок")
                        else Load.Ready(if (overLastKnown && shown != null) keepOrder(shown.data, it) else it)
                    },
                    { e -> shown ?: Load.Error(e.userMessage()) },
                ),
            )
        }
    }

    /** Свежие полки на местах прежних (по названию), новые — в конце: экран не перетасовывается под руками. */
    private fun keepOrder(old: List<Section>, fresh: List<Section>): List<Section> {
        val left = fresh.toMutableList()
        val kept = old.mapNotNull { o ->
            val i = left.indexOfFirst { it.title == o.title && it.subtitle == o.subtitle }
            if (i < 0) null else left.removeAt(i)
        }
        return kept + left
    }

    private suspend fun loadTrendsInternal() {
        val started = epoch
        val r = runCatching {
            coroutineScope {
                val moods = async { runCatching { music.moodsAndGenres() }.getOrDefault(emptyList()) }
                val charts = async { runCatching { music.charts() }.getOrDefault(emptyList()) }
                val releases = async { runCatching { music.newReleases() }.getOrDefault(emptyList()) }
                val m = moods.await(); val c = charts.await(); val n = releases.await()
                if (m.isEmpty() && c.isEmpty() && n.isEmpty()) error("Не удалось загрузить тренды")
                TrendsData(m, c + n)
            }
        }
        if (started != epoch) return
        data.update { s ->
            s.copy(trends = r.fold({ Load.Ready(it) }, { e -> if (s.trends is Load.Ready && s.refreshing) s.trends else Load.Error(e.userMessage()) }))
        }
    }
}
