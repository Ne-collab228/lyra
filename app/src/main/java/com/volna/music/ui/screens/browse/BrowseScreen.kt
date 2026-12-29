package com.volna.music.ui.screens.browse

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import com.volna.music.ui.components.BrowseCard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.model.BrowseEndpoint
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.Section
import com.volna.music.ui.components.BackButton
import com.volna.music.ui.components.BrowseItemRow
import com.volna.music.ui.components.EmptyState
import com.volna.music.ui.components.ErrorState
import com.volna.music.ui.components.ItemActions
import com.volna.music.ui.components.ListSkeleton
import com.volna.music.ui.components.Load
import com.volna.music.ui.components.LocalChromeBottomPadding
import com.volna.music.ui.components.SectionHeader
import com.volna.music.ui.components.Shelf
import com.volna.music.ui.components.userMessage
import com.volna.music.ui.navigation.LocalNavigator
import com.volna.music.ui.navigation.rememberItemActions
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class BrowseViewModel @Inject constructor(private val music: MusicRepository) : ViewModel() {
    private val _state = MutableStateFlow<Load<List<Section>>>(Load.Loading)
    val state: StateFlow<Load<List<Section>>> = _state
    private var loadedKey: String? = null

    private var endpoint: BrowseEndpoint? = null
    private var continuation: String? = null
    private var moreJob: Job? = null
    /** true, если следующую порцию получить не удалось: показываем «Повторить». */
    private val _moreFailed = MutableStateFlow(false)
    val moreFailed: StateFlow<Boolean> = _moreFailed

    fun load(endpoint: BrowseEndpoint, force: Boolean = false) {
        val key = endpoint.browseId + endpoint.params
        if (!force && loadedKey == key && _state.value is Load.Ready) return
        loadedKey = key
        this.endpoint = endpoint
        continuation = null
        moreJob?.cancel()
        _moreFailed.value = false
        _state.value = Load.Loading
        viewModelScope.launch {
            _state.value = runCatching { music.browsePage(endpoint) }.fold(
                {
                    // продолжение есть смысл догружать только у страницы с одним списком
                    continuation = it.continuation.takeIf { _ -> it.items.size == 1 }
                    if (it.items.isEmpty()) Load.Error("Здесь пока ничего нет") else Load.Ready(it.items)
                },
                { Load.Error(it.userMessage()) },
            )
        }
    }

    /** Следующая порция сетки. [retry] — пользователь нажал «Повторить». */
    fun loadMore(retry: Boolean = false) {
        val from = endpoint ?: return
        val token = continuation ?: return
        if (moreJob?.isActive == true || (_moreFailed.value && !retry)) return
        _moreFailed.value = false
        moreJob = viewModelScope.launch {
            runCatching { music.browsePage(from, token) }.fold(
                { page ->
                    val section = (_state.value as? Load.Ready)?.data?.singleOrNull() ?: return@launch
                    val added = page.items.flatMap { it.items }
                    continuation = page.continuation.takeIf { added.isNotEmpty() }
                    _state.value = Load.Ready(listOf(section.copy(items = (section.items + added).distinct())))
                },
                { if (it is CancellationException) throw it else _moreFailed.value = true },
            )
        }
    }
}

/** Страница «Ещё» у полки и страницы настроений/жанров. */
@Composable
fun BrowseScreen(
    browseId: String,
    params: String?,
    title: String,
    vm: BrowseViewModel = hiltViewModel(key = "browse:$browseId:$params"),
) {
    val endpoint = BrowseEndpoint(browseId, params)
    LaunchedEffect(browseId, params) { vm.load(endpoint) }
    val state by vm.state.collectAsStateWithLifecycle()
    val moreFailed by vm.moreFailed.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val actions = rememberItemActions()
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottom = LocalChromeBottomPadding.current

    Column(Modifier.fillMaxSize().padding(top = top)) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            BackButton(nav.back)
            Text(title.ifBlank { "Подборка" }, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 12.dp), maxLines = 1)
        }
        when (val s = state) {
            Load.Loading -> ListSkeleton(8)
            is Load.Error -> ErrorState(s.message, { vm.load(endpoint, force = true) })
            is Load.Ready -> {
                val grid = s.data.singleOrNull()?.takeIf { sec -> sec.items.none { it is BrowseItem.TrackItem } }
                if (grid == null) BrowseSections(s.data, actions, bottom)
                else BrowseGrid(
                    grid, title, actions, bottom, moreFailed = moreFailed,
                    onNearEnd = { vm.loadMore() }, onRetryMore = { vm.loadMore(retry = true) },
                )
            }
        }
    }
}

/** Страница из одного списка карточек («Альбомы», «Синглы и выпуски»): листается вниз, колонки по ширине окна. */
@Composable
fun BrowseGrid(
    section: Section,
    pageTitle: String,
    actions: ItemActions,
    bottom: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
    moreFailed: Boolean = false,
    onNearEnd: () -> Unit = {},
    onRetryMore: () -> Unit = {},
) {
    val grid = rememberLazyGridState()
    val count = section.items.size
    val nearEnd by remember(grid) {
        derivedStateOf { grid.layoutInfo.let { (it.visibleItemsInfo.lastOrNull()?.index ?: 0) >= it.totalItemsCount - 6 } }
    }
    LaunchedEffect(nearEnd, count) { if (nearEnd) onNearEnd() }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val side = 16.dp
        val gap = 14.dp
        val card = com.volna.music.ui.LocalCardWidth.current
        // не меньше двух колонок: на узком телефоне карточки чуть меньше обычных
        val columns = ((maxWidth - side * 2 + gap) / (card + gap)).toInt().coerceAtLeast(2)
        val cell = (maxWidth - side * 2 - gap * (columns - 1)) / columns
        CompositionLocalProvider(com.volna.music.ui.LocalCardWidth provides cell) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns), state = grid, modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = side, end = side, top = 8.dp, bottom = bottom + 16.dp),
                horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                if (section.title.isNotBlank() && !section.title.equals(pageTitle, ignoreCase = true)) {
                    item(span = { GridItemSpan(maxLineSpan) }) { Text(section.title, style = MaterialTheme.typography.titleLarge) }
                }
                items(section.items) { item ->
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) { BrowseCard(item, emptyList(), actions) }
                }
                if (moreFailed) item(span = { GridItemSpan(maxLineSpan) }) {
                    TextButton(onClick = onRetryMore) { Text("Не удалось загрузить дальше. Повторить") }
                }
            }
        }
    }
}

@Composable
fun BrowseSections(sections: List<Section>, actions: ItemActions, bottom: androidx.compose.ui.unit.Dp, modifier: Modifier = Modifier) {
    LazyColumn(modifier, contentPadding = PaddingValues(bottom = bottom + 16.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        items(sections, key = { it.title + it.items.size }) { s ->
            val tracksOnly = s.items.isNotEmpty() && s.items.all { it is BrowseItem.TrackItem }
            if (tracksOnly) {
                Column {
                    SectionHeader(s.title, subtitle = s.subtitle)
                    val tracks = s.items.map { (it as BrowseItem.TrackItem).track }
                    s.items.forEach { BrowseItemRow(it, tracks, actions) }
                }
            } else {
                Shelf(s, actions)
            }
        }
    }
}
