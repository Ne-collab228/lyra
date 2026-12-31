package com.volna.music.ui.screens.artist

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.volna.music.domain.ArtistCatalog
import com.volna.music.domain.ArtistCatalogCache
import com.volna.music.domain.ArtistCatalogLoader
import com.volna.music.domain.DownloadItem
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.RELEASE_BATCH
import com.volna.music.domain.TrackFilter
import com.volna.music.domain.searchWords
import com.volna.music.domain.TrackSort
import com.volna.music.domain.model.Track
import com.volna.music.domain.sortTracks
import com.volna.music.ui.components.BackButton
import com.volna.music.ui.components.EmptyState
import com.volna.music.ui.components.ErrorState
import com.volna.music.ui.components.ListSkeleton
import com.volna.music.ui.components.LocalChromeBottomPadding
import com.volna.music.ui.components.PillChip
import com.volna.music.ui.components.TrackRow
import com.volna.music.ui.components.TrackTableHeader
import com.volna.music.ui.components.glass
import com.volna.music.ui.components.glassContentColor
import com.volna.music.ui.components.horizontalWheelScroll
import com.volna.music.ui.components.pluralRu
import com.volna.music.ui.components.tracksCountText
import com.volna.music.ui.navigation.ActionsViewModel
import com.volna.music.ui.navigation.LocalNavigator
import com.volna.music.ui.screens.search.SearchField
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject

data class ArtistTracksUi(
    val artistName: String = "",
    val tracks: List<Track> = emptyList(),
    val sort: TrackSort = TrackSort.NEWEST,
    val loadedReleases: Int = 0,
    val totalReleases: Int = 0,
    /** Список выпусков ещё составляется. */
    val listing: Boolean = true,
    val finished: Boolean = false,
    val failedReleases: Int = 0,
    val listFailed: Boolean = false,
    val songsFailed: Boolean = false,
    val limit: Int = RELEASE_BATCH,
    val stopped: Boolean = false,
) {
    /** Сколько выпусков грузится сейчас. */
    val targetReleases: Int get() = minOf(totalReleases, limit)
    /** Есть ещё не запрошенные выпуски. */
    val canLoadMore: Boolean get() = finished && !stopped && totalReleases > limit
    /** В списке не все треки артиста: для «старых» и «алфавита» это меняет смысл порядка. */
    val incomplete: Boolean get() = !finished || listFailed || loadedReleases < totalReleases
}

internal fun artistTracksUi(c: ArtistCatalog, sort: TrackSort) = ArtistTracksUi(
    artistName = c.artistName,
    tracks = sortTracks(c.datedTracks(), sort),
    sort = sort,
    loadedReleases = c.loadedReleases,
    totalReleases = c.releases.size,
    listing = !c.releasesComplete && !c.listFailed,
    finished = c.finished,
    failedReleases = if (c.finished) c.failed.size else 0,
    listFailed = c.finished && c.listFailed,
    songsFailed = c.finished && c.songsFailed,
    limit = c.limit,
    stopped = c.stopped,
)

@HiltViewModel
class ArtistTracksViewModel @Inject constructor(
    private val music: MusicRepository,
    private val cache: ArtistCatalogCache,
) : ViewModel() {
    /** Поиск по списку: живёт вместе с экраном, поэтому не теряется при переходе в альбом и обратно. */
    var query by mutableStateOf("")

    private val artist = MutableStateFlow<String?>(null)
    private val sort = MutableStateFlow(TrackSort.NEWEST)
    private val _attempt = MutableStateFlow(0)
    /** Растёт при «Повторить»: экран перезапускает загрузку. */
    val attempt: StateFlow<Int> = _attempt

    @OptIn(ExperimentalCoroutinesApi::class)
    val ui: StateFlow<ArtistTracksUi> = combine(
        artist.filterNotNull().flatMapLatest { id ->
            // у артиста могут быть сотни выпусков: список пересобирается не чаще четырёх раз в секунду
            cache.entry(id).state.transform { emit(it); delay(250) }
        },
        sort,
    ) { c, s -> artistTracksUi(c, s) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ArtistTracksUi())

    /** Загрузка живёт, пока вызывающая корутина (экран) не отменена; загруженное остаётся в [cache]. */
    suspend fun run(artistId: String) {
        artist.value = artistId
        val entry = cache.entry(artistId)
        entry.lock.withLock { ArtistCatalogLoader(music).load(artistId, entry.state) }
    }

    fun setSort(value: TrackSort) { sort.value = value }

    fun retry() {
        val id = artist.value ?: return
        cache.entry(id).state.update { it.copy(finished = false) }
        _attempt.value++
    }

    fun loadMore() {
        val id = artist.value ?: return
        cache.entry(id).state.update { it.copy(limit = it.limit + RELEASE_BATCH, finished = false) }
        _attempt.value++
    }
}

@Composable
fun ArtistTracksScreen(
    id: String,
    vm: ArtistTracksViewModel = hiltViewModel(key = "artistTracks:$id"),
    actions: ActionsViewModel = hiltViewModel(),
) {
    val attempt by vm.attempt.collectAsStateWithLifecycle()
    LaunchedEffect(id, attempt) { vm.run(id) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val now by actions.now.collectAsStateWithLifecycle()
    val downloads by actions.downloads.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    // «Слушать», «Перемешать» и нажатие на трек играют то, что видно
    val shown = rememberFiltered(ui.tracks, vm.query, ui.artistName)
    ArtistTracksContent(
        ui = ui, currentVideoId = now.videoId, isPlaying = now.isPlaying, downloads = downloads,
        onBack = nav.back, onSort = vm::setSort, onRetry = vm::retry, onLoadMore = vm::loadMore,
        onTrack = { actions.play(it, shown) },
        onPlayAll = { actions.playAll(shown) },
        onShuffle = { actions.playAll(shown, shuffle = true) },
        onTrackMenu = actions::menu,
        query = vm.query, onQuery = { vm.query = it }, shown = shown,
    )
}

@Composable
internal fun rememberFiltered(tracks: List<Track>, query: String, artistName: String): List<Track> {
    val filter = remember(tracks, artistName) { TrackFilter(tracks, artistName) }
    return remember(filter, query) { filter.filter(query) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ArtistTracksContent(
    ui: ArtistTracksUi,
    currentVideoId: String?,
    isPlaying: Boolean,
    downloads: Map<String, DownloadItem>,
    onBack: () -> Unit,
    onSort: (TrackSort) -> Unit,
    onRetry: () -> Unit,
    onTrack: (Track) -> Unit,
    onPlayAll: () -> Unit,
    onShuffle: () -> Unit,
    onTrackMenu: (Track) -> Unit,
    modifier: Modifier = Modifier,
    onLoadMore: () -> Unit = {},
    query: String = "",
    onQuery: (String) -> Unit = {},
    shown: List<Track> = rememberFiltered(ui.tracks, query, ui.artistName),
) {
    val searching = searchWords(query).isNotEmpty()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val list = rememberLazyListState()
    val bottom = LocalChromeBottomPadding.current
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val wide = com.volna.music.ui.LocalWideRows.current

    // Esc и «назад» сначала очищают поиск
    BackHandler(enabled = query.isNotEmpty()) { onQuery(""); focus.clearFocus() }

    Column(modifier.fillMaxSize().padding(top = top)) {
        Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            BackButton(onBack)
            Column(Modifier.padding(start = 12.dp)) {
                Text("Все треки", style = MaterialTheme.typography.titleLarge, maxLines = 1)
                if (ui.artistName.isNotBlank()) Text(
                    ui.artistName, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        SearchField(
            query, { onQuery(it); list.requestScrollToItem(0) },
            onSubmit = { keyboard?.hide(); focus.clearFocus() },
            onClear = { onQuery(""); list.requestScrollToItem(0) },
            modifier = Modifier.padding(horizontal = 16.dp).widthIn(max = 560.dp),
            placeholder = "Название, альбом, гость",
        )
        LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottom + 16.dp)) {
            item(key = "controls") {
                val buttons: @Composable () -> Unit = {
                    Button(
                        onClick = onPlayAll, enabled = shown.isNotEmpty(), modifier = Modifier.height(44.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF0A0A0C)),
                        border = com.volna.music.ui.components.whiteButtonBorder,
                        contentPadding = PaddingValues(horizontal = 20.dp),
                    ) {
                        Icon(Icons.Rounded.PlayArrow, null, Modifier.size(22.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Слушать", style = MaterialTheme.typography.labelLarge)
                    }
                    Row(
                        Modifier.height(44.dp).glass(CircleShape, density = 0.45f)
                            .clickable(enabled = shown.isNotEmpty(), onClick = onShuffle).padding(horizontal = 18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Shuffle, null, Modifier.size(20.dp), tint = glassContentColor)
                        Spacer(Modifier.width(8.dp))
                        Text("Перемешать", style = MaterialTheme.typography.labelLarge, color = glassContentColor)
                    }
                }
                val chip: @Composable (TrackSort) -> Unit = { s ->
                    PillChip(s.label, selected = ui.sort == s, onClick = {
                        if (ui.sort != s) {
                            onSort(s)
                            list.requestScrollToItem(0)
                        }
                    })
                }
                if (wide) FlowRow(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    buttons()
                    Spacer(Modifier.width(16.dp))
                    TrackSort.entries.forEach { chip(it) }
                } else Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { buttons() }
                    val chips = rememberLazyListState()
                    LazyRow(
                        state = chips, modifier = Modifier.fillMaxWidth().horizontalWheelScroll(chips),
                        contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) { items(TrackSort.entries) { chip(it) } }
                }
            }
            item(key = "status") { if (searching) SearchStatus(ui, shown.size, onLoadMore) else LoadStatus(ui, onLoadMore) }
            if (wide && shown.isNotEmpty()) item(key = "cols") { TrackTableHeader(numbered = false) }
            items(shown, key = { it.videoId }) { t ->
                val d = downloads[t.videoId]
                TrackRow(
                    t, onClick = { onTrack(t) }, onMore = { onTrackMenu(t) },
                    isCurrent = t.videoId == currentVideoId, isPlaying = isPlaying,
                    downloadStatus = d?.status, downloadProgress = d?.progress ?: 0f,
                )
            }
            if (searching && shown.isEmpty()) item(key = "nothing") { NothingFound(ui, query, onRetry, onLoadMore) }
            else if (ui.tracks.isEmpty()) item(key = "empty") {
                when {
                    !ui.finished -> ListSkeleton(6)
                    ui.failedReleases > 0 || ui.listFailed || ui.songsFailed -> ErrorState("Не удалось загрузить треки", onRetry)
                    else -> EmptyState(Icons.Rounded.MusicNote, "Здесь пока нет треков")
                }
            }
            if (shown.isNotEmpty() && (ui.failedReleases > 0 || ui.listFailed || ui.songsFailed)) item(key = "errors") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                    val color = MaterialTheme.colorScheme.onSurfaceVariant
                    if (ui.failedReleases > 0) Text("Не удалось загрузить ${releasesText(ui.failedReleases)}", color = color)
                    if (ui.listFailed) Text("Список выпусков получен не полностью", color = color)
                    if (ui.songsFailed) Text("Не удалось загрузить список «Песни»", color = color)
                    TextButton(onClick = onRetry, contentPadding = PaddingValues(0.dp)) { Text("Повторить") }
                }
            }
        }
    }
}

@Composable
private fun LoadStatus(ui: ArtistTracksUi, onLoadMore: () -> Unit) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
        val text = when {
            ui.finished && ui.totalReleases > ui.limit -> "${tracksCountText(ui.tracks.size)}. Загружено ${releasesText(ui.loadedReleases)} из ${ui.totalReleases}"
            ui.finished -> if (ui.tracks.isEmpty()) null else tracksCountText(ui.tracks.size)
            ui.listing && ui.totalReleases == 0 -> "Ищем выпуски…"
            ui.listing -> "Ищем выпуски: найдено ${ui.totalReleases}"
            else -> "Загружено ${tracksCountText(ui.tracks.size)}, выпусков ${ui.loadedReleases} из ${ui.targetReleases}"
        }
        if (text != null) Text(text, style = MaterialTheme.typography.bodyMedium, color = color)
        if (ui.incomplete && ui.sort != TrackSort.NEWEST && ui.tracks.isNotEmpty()) {
            Text(
                if (ui.sort == TrackSort.OLDEST) "Список неполный: самые старые треки могут быть ещё не загружены"
                else "Список неполный: по алфавиту стоят только загруженные треки",
                style = MaterialTheme.typography.bodyMedium, color = color,
            )
        }
        if (ui.canLoadMore) TextButton(onClick = onLoadMore, contentPadding = PaddingValues(0.dp)) { Text("Загрузить ещё") }
        LoadProgress(ui)
    }
}

@Composable
private fun LoadProgress(ui: ArtistTracksUi) {
    if (ui.finished) return
    val m = Modifier.fillMaxWidth().padding(top = 8.dp).height(3.dp).background(Color.Transparent)
    if (ui.listing || ui.targetReleases == 0) LinearProgressIndicator(m)
    else LinearProgressIndicator({ ui.loadedReleases.toFloat() / ui.targetReleases }, m)
}

/** Что известно о неполноте списка, по которому идёт поиск; null — загружено всё. */
internal fun searchIncomplete(ui: ArtistTracksUi): String? = when {
    !ui.incomplete -> null
    ui.listing && !ui.finished -> "Список ещё неполный: ищем выпуски"
    ui.totalReleases == 0 -> "Список неполный: выпуски не загрузились"
    ui.finished -> "Список неполный: искали в ${ui.loadedReleases} выпусках из ${ui.totalReleases}"
    else -> "Список ещё неполный: загружено выпусков ${ui.loadedReleases} из ${ui.targetReleases}"
}

@Composable
private fun SearchStatus(ui: ArtistTracksUi, found: Int, onLoadMore: () -> Unit) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
        if (found > 0) {
            Text("Найдено: ${tracksCountText(found)}", style = MaterialTheme.typography.bodyMedium, color = color)
            searchIncomplete(ui)?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = color) }
            if (ui.canLoadMore) TextButton(onClick = onLoadMore, contentPadding = PaddingValues(0.dp)) { Text("Загрузить ещё") }
        }
        LoadProgress(ui)
    }
}

@Composable
private fun NothingFound(ui: ArtistTracksUi, query: String, onRetry: () -> Unit, onLoadMore: () -> Unit) {
    val incomplete = searchIncomplete(ui)
    when {
        !ui.finished -> EmptyState(Icons.Rounded.SearchOff, "Пока не найдено", incomplete)
        ui.canLoadMore -> EmptyState(Icons.Rounded.SearchOff, "Ничего не найдено", incomplete, actionLabel = "Загрузить ещё", onAction = onLoadMore)
        incomplete != null -> EmptyState(Icons.Rounded.SearchOff, "Ничего не найдено", incomplete, actionLabel = "Повторить", onAction = onRetry)
        else -> EmptyState(Icons.Rounded.SearchOff, "Ничего не найдено", "У артиста нет треков по запросу «${query.trim()}»")
    }
}

/** «1 выпуск», «3 выпуска», «12 выпусков» (винительный и именительный совпадают). */
internal fun releasesText(n: Int): String = "$n ${pluralRu(n, "выпуск", "выпуска", "выпусков")}"
