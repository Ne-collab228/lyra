package com.volna.music.ui.screens.search

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.NorthWest
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.MoodCategory
import com.volna.music.domain.model.SearchFilter
import com.volna.music.domain.model.Section
import com.volna.music.domain.model.Track
import com.volna.music.ui.components.BrowseItemRow
import com.volna.music.ui.components.Cover
import com.volna.music.ui.components.EmptyState
import com.volna.music.ui.components.ErrorState
import com.volna.music.ui.components.GenreTile
import com.volna.music.ui.components.ItemActions
import com.volna.music.ui.components.ListSkeleton
import com.volna.music.ui.components.Load
import com.volna.music.ui.components.LocalChromeBottomPadding
import com.volna.music.ui.components.LocalReselectTick
import com.volna.music.ui.components.PillChip
import com.volna.music.ui.components.SectionHeader
import com.volna.music.ui.components.SkeletonBox
import com.volna.music.ui.components.TrackRow
import com.volna.music.ui.components.clickableScale
import com.volna.music.ui.components.glass
import com.volna.music.ui.navigation.LocalNavigator
import com.volna.music.domain.QueueSource
import com.volna.music.ui.navigation.Route
import com.volna.music.ui.navigation.rememberItemActions
import com.volna.music.ui.theme.volna

@Composable
fun SearchScreen(vm: SearchViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val actions = rememberItemActions(QueueSource.Search)
    SearchContent(
        ui = ui, actions = actions,
        onQuery = vm::onQueryChange, onSubmit = { vm.submit(it) }, onFilter = vm::setFilter,
        onClear = vm::clear, onRetry = vm::retry,
        onRemoveHistory = vm::removeHistory, onClearHistory = vm::clearHistory,
        onMood = { m -> nav.push(Route.Browse(m.endpoint.browseId, m.endpoint.params, m.title)) },
        onPlayLinked = vm::playLinked,
        onOpenLink = { l -> vm.routeFor(l)?.let(nav.push) },
    )
}

val SearchFilter.label: String
    get() = when (this) {
        SearchFilter.ALL -> "Всё"
        SearchFilter.SONGS -> "Треки"
        SearchFilter.VIDEOS -> "Видео"
        SearchFilter.ALBUMS -> "Альбомы"
        SearchFilter.ARTISTS -> "Артисты"
        SearchFilter.PLAYLISTS -> "Плейлисты"
    }

@Composable
fun SearchContent(
    ui: SearchUi,
    actions: ItemActions,
    onQuery: (String) -> Unit,
    onSubmit: (String) -> Unit,
    onFilter: (SearchFilter) -> Unit,
    onClear: () -> Unit,
    onRetry: () -> Unit,
    onRemoveHistory: (String) -> Unit,
    onClearHistory: () -> Unit,
    onMood: (MoodCategory) -> Unit,
    onPlayLinked: (Track) -> Unit,
    onOpenLink: (LinkUi) -> Unit,
    modifier: Modifier = Modifier,
) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottom = LocalChromeBottomPadding.current
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val listState = rememberLazyListState()
    val tick = LocalReselectTick.current
    LaunchedEffect(tick) { if (tick > 0) { listState.animateScrollToItem(0); onClear() } }
    BackHandler(enabled = ui.query.isNotEmpty()) { onClear(); focus.clearFocus() }
    // desktop: Ctrl+F ставит курсор в поле поиска
    val fieldFocus = remember { FocusRequester() }
    val focusToken = com.volna.music.ui.LocalSearchFocusRequest.current
    LaunchedEffect(focusToken?.pending) {
        if (focusToken != null && focusToken.pending) { runCatching { fieldFocus.requestFocus() }; focusToken.pending = false }
    }

    Column(modifier.fillMaxSize().padding(top = top)) {
        com.volna.music.ui.components.ScreenTitle("Поиск")
        SearchField(
            ui.query, onQuery,
            onSubmit = { onSubmit(ui.query); keyboard?.hide(); focus.clearFocus() },
            onClear = { onClear() },
            modifier = Modifier.padding(horizontal = 16.dp),
            focusRequester = fieldFocus,
        )
        Spacer(Modifier.height(12.dp))

        val link = ui.link
        when {
            link != null -> LinkResult(link, onPlayLinked, onOpenLink)
            ui.submitted != null -> ResultsView(ui, actions, onFilter, onRetry, listState, bottom)
            ui.query.isNotBlank() -> SuggestionsView(ui.suggestions, onSubmit = { onSubmit(it); keyboard?.hide(); focus.clearFocus() }, onFill = onQuery, bottom = bottom)
            else -> IdleView(ui, onSubmit, onQuery, onRemoveHistory, onClearHistory, onMood, onRetry, listState, bottom)
        }
    }
}

@Composable
fun SearchField(
    value: String, onValue: (String) -> Unit, onSubmit: () -> Unit, onClear: () -> Unit, modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    placeholder: String = "Треки, артисты, ссылка YouTube",
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().height(56.dp).clip(CircleShape).glass(CircleShape, density = 0.5f).padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Search, null, tint = colors.onSurfaceVariant)
        Spacer(Modifier.width(12.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant, maxLines = 1)
            BasicTextField(
                value = value, onValueChange = onValue, singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
                modifier = Modifier.fillMaxWidth().let { m -> if (focusRequester != null) m.focusRequester(focusRequester) else m },
            )
        }
        if (value.isNotEmpty()) {
            IconButton(onClick = onClear, Modifier.size(32.dp)) { Icon(Icons.Rounded.Close, "Очистить", tint = colors.onSurfaceVariant) }
        }
    }
}

@Composable
private fun IdleView(
    ui: SearchUi, onSubmit: (String) -> Unit, onFill: (String) -> Unit,
    onRemove: (String) -> Unit, onClearHistory: () -> Unit, onMood: (MoodCategory) -> Unit,
    onRetry: () -> Unit, state: androidx.compose.foundation.lazy.LazyListState, bottom: androidx.compose.ui.unit.Dp,
) {
    val tiles = MaterialTheme.volna.genreTiles
    val moodCols = if (com.volna.music.ui.LocalWideRows.current) 4 else 2
    LazyColumn(state = state, contentPadding = PaddingValues(bottom = bottom + 16.dp)) {
        if (ui.history.isNotEmpty()) {
            item(key = "hist_h") {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Недавние запросы", style = MaterialTheme.typography.headlineSmall.copy(fontSize = 22.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.ExtraBold), modifier = Modifier.weight(1f))
                    TextButton(onClick = onClearHistory) { Text("Очистить") }
                }
            }
            items(ui.history, key = { "h_$it" }) { q ->
                Row(
                    Modifier.fillMaxWidth().height(52.dp).clickable { onSubmit(q) }.padding(start = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.History, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(16.dp))
                    Text(q, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    IconButton(onClick = { onFill(q) }) { Icon(Icons.Rounded.NorthWest, "Вставить «$q» в строку", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                    IconButton(onClick = { onRemove(q) }) { Icon(Icons.Rounded.Close, "Удалить «$q» из истории", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
        item(key = "moods_h") { SectionHeader("Жанры и настроения") }
        item(key = "gap") { Spacer(Modifier.height(12.dp)) }
        when (val m = ui.moods) {
            Load.Loading -> item {
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    repeat(3) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            SkeletonBox(Modifier.weight(1f).height(88.dp), RoundedCornerShape(16.dp))
                            SkeletonBox(Modifier.weight(1f).height(88.dp), RoundedCornerShape(16.dp))
                        }
                    }
                }
            }
            is Load.Error -> item { ErrorState(m.message, onRetry) }
            is Load.Ready -> {
                items(m.data.chunked(moodCols).withIndex().toList(), key = { "mood_${it.index}" }) { (row, pair) ->
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        pair.forEachIndexed { i, mood ->
                            val color = mood.color?.let { androidx.compose.ui.graphics.Color(it.toInt() or 0xFF000000.toInt()) } ?: tiles[(row * moodCols + i) % tiles.size]
                            GenreTile(mood.title, color, { onMood(mood) }, Modifier.weight(1f))
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun SuggestionsView(suggestions: List<String>, onSubmit: (String) -> Unit, onFill: (String) -> Unit, bottom: androidx.compose.ui.unit.Dp) {
    LazyColumn(contentPadding = PaddingValues(bottom = bottom + 16.dp)) {
        items(suggestions, key = { "s_$it" }) { s ->
            Row(
                Modifier.fillMaxWidth().height(52.dp).clickable { onSubmit(s) }.padding(start = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Search, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(16.dp))
                Text(s, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconButton(onClick = { onFill(s) }) { Icon(Icons.Rounded.NorthWest, "Подставить «$s»", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}

@Composable
private fun ResultsView(
    ui: SearchUi, actions: ItemActions, onFilter: (SearchFilter) -> Unit, onRetry: () -> Unit,
    state: androidx.compose.foundation.lazy.LazyListState, bottom: androidx.compose.ui.unit.Dp,
) {
    Column {
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(SearchFilter.entries.toList()) { f -> PillChip(f.label, ui.filter == f, { onFilter(f) }, height = 40.dp) }
        }
        Spacer(Modifier.height(8.dp))
        when (val r = ui.results) {
            Load.Loading -> ListSkeleton(8)
            is Load.Error -> EmptyState(Icons.Rounded.SearchOff, "Ничего не найдено", r.message, actionLabel = "Повторить", onAction = onRetry)
            is Load.Ready -> LazyColumn(state = state, contentPadding = PaddingValues(bottom = bottom + 16.dp)) {
                val best = if (ui.filter == SearchFilter.ALL) r.data.firstOrNull()?.items?.firstOrNull() else null
                if (best != null) item(key = "best") { TopResult(best, r.data.first().items.mapNotNull { (it as? BrowseItem.TrackItem)?.track }, actions) }
                r.data.forEachIndexed { si, section ->
                    val tracks = section.items.mapNotNull { (it as? BrowseItem.TrackItem)?.track }
                    val list = shelfRows(si, best != null, section.items)
                    // у опустевшей полки (её единственная строка стала карточкой) заголовка нет
                    if (list.isNotEmpty() && showSectionHeader(si, best != null, section.title)) item(key = "h_$si") { SectionHeader(section.title, Modifier.padding(top = 16.dp, bottom = 4.dp)) }
                    items(list.size, key = { "r_${si}_$it" }) { i -> BrowseItemRow(list[i], tracks, actions) }
                }
            }
        }
    }
}

/** Строки полки под карточкой: ставшая карточкой вторично не рисуется. */
internal fun shelfRows(index: Int, hasTopResult: Boolean, items: List<BrowseItem>): List<BrowseItem> =
    if (index == 0 && hasTopResult) items.drop(1) else items

/** Заголовок полки не нужен, если это карточка «Лучший результат»: её заголовок уже нарисован над самой карточкой ([TopResult]). */
internal fun showSectionHeader(index: Int, hasTopResult: Boolean, title: String): Boolean =
    !(index == 0 && hasTopResult && title == com.volna.music.data.innertube.parse.ShelfParser.TOP_RESULT_TITLE)

@Composable
private fun TopResult(item: BrowseItem, queue: List<Track>, actions: ItemActions) {
    val (url, title, sub, circle, onClick) = when (item) {
        is BrowseItem.TrackItem -> TopData(item.track.thumbnailUrl, item.track.title, "Трек · " + item.track.artistsText, false) { actions.playTrack(item.track, queue.ifEmpty { listOf(item.track) }) }
        is BrowseItem.AlbumItem -> TopData(item.album.thumbnailUrl, item.album.title, "Альбом · " + item.album.artists.joinToString { it.name }, false) { actions.openAlbum(item.album.id) }
        is BrowseItem.ArtistItem -> TopData(item.artist.thumbnailUrl, item.artist.name, "Артист", true) { actions.openArtist(item.artist.id) }
        is BrowseItem.PlaylistItem -> TopData(item.playlist.thumbnailUrl, item.playlist.title, item.playlist.subtitle ?: "Плейлист", false) { actions.openPlaylist(item.playlist.id) }
    }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("Лучший результат", style = MaterialTheme.typography.headlineSmall.copy(fontSize = 26.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.ExtraBold), modifier = Modifier.padding(bottom = 12.dp, start = 4.dp))
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).glass(RoundedCornerShape(28.dp), density = 0.45f)
                .clickableScale(onClick = onClick).padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Cover(url, title, Modifier.size(88.dp), if (circle) CircleShape else RoundedCornerShape(20.dp))
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(sub, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private data class TopData(val url: String?, val title: String, val sub: String, val circle: Boolean, val onClick: () -> Unit)

@Composable
private fun LinkResult(link: LinkUi, onPlay: (Track) -> Unit, onOpen: (LinkUi) -> Unit) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Link, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Text("Ссылка YouTube", style = MaterialTheme.typography.titleMedium)
        }
        when (link) {
            LinkUi.LoadingVideo -> Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).glass(RoundedCornerShape(28.dp), density = 0.45f).padding(14.dp)) {
                SkeletonBox(Modifier.size(84.dp), RoundedCornerShape(16.dp))
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f).padding(top = 8.dp)) {
                    SkeletonBox(Modifier.fillMaxWidth(0.7f).height(18.dp)); Spacer(Modifier.height(10.dp)); SkeletonBox(Modifier.fillMaxWidth(0.4f).height(14.dp))
                }
            }
            is LinkUi.Video -> Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).glass(RoundedCornerShape(28.dp), density = 0.45f)
                    .clickableScale { onPlay(link.track) }.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Cover(link.track.thumbnailUrl, link.track.title, Modifier.size(84.dp), RoundedCornerShape(16.dp))
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(link.track.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(link.track.artistsText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    Text("Играет как аудио", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Box(Modifier.size(48.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.PlayArrow, "Играть", tint = MaterialTheme.colorScheme.onPrimary)
                }
            }
            is LinkUi.Playlist -> LinkRow("Открыть плейлист", { onOpen(link) })
            is LinkUi.Channel -> LinkRow("Открыть страницу артиста", { onOpen(link) })
            is LinkUi.Failed -> Text(link.message, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun LinkRow(text: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).glass(RoundedCornerShape(28.dp), density = 0.45f)
            .clickableScale(onClick = onClick).padding(20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f)); Icon(Icons.Rounded.PlayArrow, null) }
}
