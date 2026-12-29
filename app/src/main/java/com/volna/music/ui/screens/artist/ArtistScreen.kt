package com.volna.music.ui.screens.artist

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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.material3.ButtonDefaults
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.text.font.FontWeight
import com.volna.music.ui.components.glass
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.volna.music.ui.theme.volna
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.WaveSeed
import com.volna.music.domain.model.Artist
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.Section
import com.volna.music.domain.model.Track
import com.volna.music.ui.components.BackButton
import com.volna.music.ui.components.Cover
import com.volna.music.ui.components.ErrorState
import com.volna.music.ui.components.FadingTopBar
import com.volna.music.ui.components.ListSkeleton
import com.volna.music.ui.components.Load
import com.volna.music.ui.components.LocalChromeBottomPadding
import com.volna.music.ui.components.SectionHeader
import com.volna.music.ui.components.Shelf
import com.volna.music.ui.components.SkeletonBox
import com.volna.music.ui.components.TrackRow
import com.volna.music.ui.components.rememberCoverPalette
import com.volna.music.ui.components.toBackgroundTone
import com.volna.music.ui.components.userMessage
import com.volna.music.ui.navigation.ActionsViewModel
import com.volna.music.ui.navigation.LocalNavigator
import com.volna.music.ui.navigation.Route
import com.volna.music.ui.navigation.rememberItemActions
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ArtistViewModel @Inject constructor(
    private val music: MusicRepository,
    private val coordinator: com.volna.music.ui.navigation.UiCoordinator,
) : ViewModel() {
    private val _state = MutableStateFlow<Load<Artist>>(Load.Loading)
    val state: StateFlow<Load<Artist>> = _state
    private var loadedId: String? = null

    /** Подписка: оптимистично, при ошибке откат и понятное сообщение. */
    fun toggleSubscribe() {
        val cur = (_state.value as? Load.Ready)?.data ?: return
        val target = !cur.isSubscribed
        _state.value = Load.Ready(cur.copy(isSubscribed = target))
        viewModelScope.launch {
            runCatching { music.subscribeArtist(cur.id, target) }
                .onSuccess { coordinator.message(if (target) "Вы подписались на ${cur.name}" else "Подписка отменена") }
                .onFailure { e ->
                    val now = (_state.value as? Load.Ready)?.data
                    if (now != null && now.id == cur.id) _state.value = Load.Ready(now.copy(isSubscribed = !target))
                    coordinator.message(if (e is com.volna.music.domain.NotLoggedInException) "Войдите в аккаунт, чтобы подписываться" else e.userMessage())
                }
        }
    }

    fun load(id: String, force: Boolean = false) {
        if (!force && loadedId == id && _state.value is Load.Ready) return
        loadedId = id
        _state.value = Load.Loading
        viewModelScope.launch {
            _state.value = runCatching { music.artist(id) }.fold({ Load.Ready(it) }, { Load.Error(it.userMessage()) })
        }
    }
}

/** «Популярное» — первая секция, целиком состоящая из треков. */
fun Artist.popularTracks(): List<Track> =
    sections.firstOrNull { s -> s.items.isNotEmpty() && s.items.all { it is BrowseItem.TrackItem } }
        ?.items?.map { (it as BrowseItem.TrackItem).track }.orEmpty()

@Composable
fun ArtistScreen(
    id: String,
    vm: ArtistViewModel = hiltViewModel(key = "artist:$id"),
    actions: ActionsViewModel = hiltViewModel(),
) {
    LaunchedEffect(id) { vm.load(id) }
    val state by vm.state.collectAsStateWithLifecycle()
    val now by actions.now.collectAsStateWithLifecycle()
    val downloads by actions.downloads.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val itemActions = rememberItemActions()
    ArtistContent(
        state = state, currentVideoId = now.videoId, isPlaying = now.isPlaying,
        onBack = nav.back, onRetry = { vm.load(id, force = true) },
        onSubscribe = vm::toggleSubscribe,
        onAllTracks = { a -> nav.push(Route.ArtistTracks(a.id)) },
        onPlay = { a -> actions.playAll(a.popularTracks()) },
        onWave = { a -> actions.playWave(WaveSeed.ByArtist(a.id, a.name)) },
        onTrack = { t, list -> actions.play(t, list) },
        onTrackMenu = actions::menu,
        itemActions = itemActions,
        downloadStatuses = downloads.mapValues { it.value.status },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ArtistContent(
    state: Load<Artist>,
    currentVideoId: String?,
    isPlaying: Boolean,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onPlay: (Artist) -> Unit,
    onWave: (Artist) -> Unit,
    onSubscribe: () -> Unit = {},
    onAllTracks: (Artist) -> Unit = {},
    onTrack: (Track, List<Track>) -> Unit,
    onTrackMenu: (Track) -> Unit,
    itemActions: com.volna.music.ui.components.ItemActions,
    downloadStatuses: Map<String, com.volna.music.domain.DownloadStatus> = emptyMap(),
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val bottom = LocalChromeBottomPadding.current
    val twoCols = com.volna.music.ui.LocalWideRows.current && com.volna.music.ui.LocalCardWidth.current >= 184.dp
    Box(modifier.fillMaxSize()) {
        when (state) {
            Load.Loading -> ArtistSkeleton(onBack)
            is Load.Error -> Box(Modifier.fillMaxSize()) {
                ErrorState(state.message, onRetry, Modifier.align(Alignment.Center))
                BackButton(onBack, Modifier.statusBarsPadding().padding(8.dp))
            }
            is Load.Ready -> {
                val artist = state.data
                val popular = artist.popularTracks()
                var allPopular by remember { mutableStateOf(false) }
                LazyColumn(state = listState, contentPadding = PaddingValues(bottom = bottom + 16.dp)) {
                    item(key = "hero") { ArtistHero(artist, listState) }
                    item(key = "actions") {
                        // на узком телефоне кнопки переносятся на вторую строку, а не сжимаются
                        FlowRow(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            Button(
                                onClick = { onPlay(artist) }, enabled = popular.isNotEmpty(), modifier = Modifier.height(52.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF0A0A0C)),
                                border = com.volna.music.ui.components.whiteButtonBorder,
                                contentPadding = PaddingValues(horizontal = 24.dp),
                            ) {
                                Icon(Icons.Rounded.PlayArrow, null, Modifier.size(24.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Слушать", style = MaterialTheme.typography.labelLarge)
                            }
                            Row(
                                Modifier.height(52.dp).glass(CircleShape, density = 0.45f).clickable { onAllTracks(artist) }.padding(horizontal = 20.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.QueueMusic, null, Modifier.size(22.dp), tint = com.volna.music.ui.components.glassContentColor)
                                Spacer(Modifier.width(8.dp))
                                Text("Все треки", style = MaterialTheme.typography.labelLarge, color = com.volna.music.ui.components.glassContentColor)
                            }
                            Row(
                                Modifier.height(52.dp).glass(CircleShape, density = 0.45f).clickable { onWave(artist) }.padding(horizontal = 20.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(com.volna.music.ui.components.WaveIcon, null, Modifier.size(22.dp), tint = com.volna.music.ui.components.glassContentColor)
                                Spacer(Modifier.width(8.dp))
                                Text("Волна артиста", style = MaterialTheme.typography.labelLarge, color = com.volna.music.ui.components.glassContentColor)
                            }
                            if (artist.isSubscribed) {
                                androidx.compose.material3.OutlinedButton(onClick = onSubscribe, modifier = Modifier.height(48.dp)) { Text("Вы подписаны") }
                            } else {
                                androidx.compose.material3.OutlinedButton(onClick = onSubscribe, modifier = Modifier.height(48.dp)) { Text("Подписаться") }
                            }
                        }
                    }
                    if (popular.isNotEmpty()) {
                        item(key = "popular_h") { SectionHeader("Популярное") }
                        val shown = if (allPopular) popular else popular.take(5)
                        if (twoCols) {
                            // desktop: популярные треки в две колонки
                            itemsIndexed(shown.chunked(2), key = { i, r -> "pop_${r.first().videoId}_$i" }) { _, pair ->
                                Row(Modifier.fillMaxWidth()) {
                                    androidx.compose.runtime.CompositionLocalProvider(com.volna.music.ui.LocalWideRows provides false) {
                                        pair.forEach { t ->
                                            Box(Modifier.weight(1f)) {
                                                TrackRow(
                                                    t, onClick = { onTrack(t, popular) }, onMore = { onTrackMenu(t) },
                                                    isCurrent = t.videoId == currentVideoId, isPlaying = isPlaying,
                                                    downloadStatus = downloadStatuses[t.videoId],
                                                )
                                            }
                                        }
                                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                        } else itemsIndexed(shown, key = { i, t -> "pop_${t.videoId}_$i" }) { i, t ->
                            TrackRow(
                                t, onClick = { onTrack(t, popular) }, onMore = { onTrackMenu(t) },
                                isCurrent = t.videoId == currentVideoId, isPlaying = isPlaying,
                                downloadStatus = downloadStatuses[t.videoId],
                            )
                        }
                        if (popular.size > 5) item(key = "popular_all") {
                            TextButton(onClick = { allPopular = !allPopular }, modifier = Modifier.padding(horizontal = 8.dp)) {
                                Text(if (allPopular) "Свернуть" else "Все (${popular.size})")
                            }
                        }
                    }
                    val shelves = artist.sections.filterNot { s -> s.items.all { it is BrowseItem.TrackItem } }
                    items(shelves, key = { "s_" + it.title }) { s ->
                        Shelf(s, itemActions, Modifier.padding(top = 16.dp))
                    }
                    if (!artist.description.isNullOrBlank()) item(key = "about") {
                        AboutBlock(artist.description!!)
                    }
                }
                FadingTopBar(artist.name, listState, onBack, emptyList(), Modifier.align(Alignment.TopCenter), revealAfterItems = 1)
            }
        }
    }
}

@Composable
private fun ArtistHero(artist: Artist, listState: LazyListState) {
    // светлая тема: фото не растворяется в светлый фон (белое имя пропадало), а темнеет книзу
    val dark = MaterialTheme.volna.isDark
    Box(Modifier.fillMaxWidth().height(if (com.volna.music.ui.LocalWideRows.current) 320.dp else 380.dp)) {
        // фото растворяется в фон снизу
        Box(
            Modifier.fillMaxSize()
                .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    if (dark) drawRect(
                        Brush.verticalGradient(0f to Color.Black, 0.55f to Color.Black, 1f to Color.Transparent),
                        blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
                    )
                    else drawRect(Brush.verticalGradient(0.45f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.72f)))
                },
        ) {
            Cover(
                artist.thumbnailUrl, artist.name,
                Modifier.fillMaxSize().graphicsLayer {
                    val offset = if (listState.firstVisibleItemIndex == 0) listState.firstVisibleItemScrollOffset else 2000
                    translationY = offset * 0.5f
                },
                shape = androidx.compose.ui.graphics.RectangleShape,
            )
        }
        Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 20.dp, vertical = 4.dp)) {
            Text(
                artist.name, style = MaterialTheme.typography.displayMedium.copy(fontWeight = FontWeight.ExtraBold), color = Color.White,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            artist.subscribersText?.let {
                Text(it, style = MaterialTheme.typography.titleMedium, color = Color.White.copy(alpha = 0.78f))
            }
        }
    }
}

@Composable
private fun AboutBlock(text: String) {
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 24.dp)) {
        Text("Об артисте", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(
            text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (expanded) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clickable { expanded = !expanded },
        )
    }
}

@Composable
private fun ArtistSkeleton(onBack: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().height(380.dp)) {
            SkeletonBox(Modifier.fillMaxSize(), androidx.compose.ui.graphics.RectangleShape)
            BackButton(onBack, Modifier.statusBarsPadding().padding(8.dp))
        }
        Spacer(Modifier.height(16.dp))
        ListSkeleton(5)
    }
}
