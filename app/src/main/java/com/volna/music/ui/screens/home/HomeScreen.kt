package com.volna.music.ui.screens.home

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import com.volna.music.ui.components.GlassCapsule
import com.volna.music.ui.components.PillChip
import com.volna.music.ui.components.brandBrush
import com.volna.music.ui.components.glass
import com.volna.music.ui.components.glassContentColor
import com.volna.music.ui.components.fadeEdge
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.foundation.lazy.itemsIndexed
import com.volna.music.ui.components.cascadeIn
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.volna.music.domain.model.Section
import com.volna.music.ui.components.EmptyState
import com.volna.music.ui.components.ErrorState
import com.volna.music.ui.components.GenreTile
import com.volna.music.ui.components.ItemActions
import com.volna.music.ui.components.Load
import com.volna.music.ui.components.LocalChromeBottomPadding
import com.volna.music.ui.components.LocalReselectTick
import com.volna.music.ui.components.SectionHeader
import com.volna.music.ui.components.Shelf
import com.volna.music.ui.components.ShelfSkeleton
import com.volna.music.ui.components.clickableScale
import com.volna.music.ui.navigation.CollectionTab
import com.volna.music.ui.navigation.LocalNavigator
import com.volna.music.ui.navigation.Route
import com.volna.music.ui.navigation.Tab
import com.volna.music.ui.navigation.rememberItemActions
import com.volna.music.ui.navigation.ActionsViewModel
import com.volna.music.ui.theme.volna

@Composable
fun HomeScreen(
    vm: HomeViewModel = hiltViewModel(),
    waveVm: WaveViewModel = hiltViewModel(),
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val wave by waveVm.ui.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val actions = rememberItemActions()
    val actionsVm = hiltViewModel<ActionsViewModel>()
    val month by hiltViewModel<com.volna.music.ui.screens.stats.MonthStatsViewModel>().ui.collectAsStateWithLifecycle()
    var sheet by remember { mutableStateOf(false) }

    HomeContent(
        ui = ui, wave = wave, actions = actions,
        onTab = vm::selectTab, onRefresh = vm::refresh, onRetry = vm::retry,
        onWavePlay = waveVm::playPause, onWaveSettings = { sheet = true },
        onQuick = { target ->
            when (target) {
                QuickTarget.Liked -> nav.push(Route.Liked)
                else -> {
                    actionsVm.coordinator.requestCollection(target.tab!!)
                    nav.selectTab(Tab.Collection)
                }
            }
        },
        month = month, onOpenStats = { nav.push(Route.Stats) },
        onProfile = { nav.selectTab(Tab.Profile) },
        onSettings = { nav.selectTab(Tab.Profile) },
        onNewPlaylist = {
            actionsVm.coordinator.requestCollection(CollectionTab.Playlists)
            nav.selectTab(Tab.Collection)
        },
        onMood = { m -> nav.push(Route.Browse(m.endpoint.browseId, m.endpoint.params, m.title)) },
    )
    if (sheet) {
        WaveSettingsSheet(
            settings = wave.settings,
            onChange = waveVm::update,
            onReset = waveVm::reset,
            onApply = { waveVm.applyAndListen(); sheet = false },
            onDismiss = { sheet = false },
        )
    }
}

enum class QuickTarget(val label: String, val icon: ImageVector, val tab: CollectionTab?) {
    Liked("Мне нравится", Icons.Rounded.ThumbUp, null),
    History("История", Icons.Rounded.History, CollectionTab.History),
    Downloads("Скачанное", Icons.Rounded.Download, CollectionTab.Downloads),
    Playlists("Плейлисты", Icons.Rounded.LibraryMusic, CollectionTab.Playlists),
    Albums("Альбомы", Icons.Rounded.Album, CollectionTab.Albums),
    Artists("Артисты", Icons.Rounded.Person, CollectionTab.Artists),
}

fun greetingFor(hour: Int): String = when (hour) {
    in 5..11 -> "Доброе утро"
    in 12..17 -> "Добрый день"
    in 18..22 -> "Добрый вечер"
    else -> "Доброй ночи"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeContent(
    ui: HomeUi,
    wave: WaveUi,
    actions: ItemActions,
    onTab: (HomeTab) -> Unit,
    onRefresh: () -> Unit,
    onRetry: () -> Unit,
    onWavePlay: () -> Unit,
    onWaveSettings: () -> Unit,
    onQuick: (QuickTarget) -> Unit,
    onProfile: () -> Unit,
    onMood: (com.volna.music.domain.model.MoodCategory) -> Unit,
    modifier: Modifier = Modifier,
    onSettings: () -> Unit = {},
    onNewPlaylist: () -> Unit = {},
    month: com.volna.music.ui.screens.stats.MonthCardUi? = null,
    onOpenStats: () -> Unit = {},
    @Suppress("UNUSED_PARAMETER")
    hour: Int = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY),
) {
    val listState = rememberLazyListState()
    val tick = LocalReselectTick.current
    LaunchedEffect(tick) { if (tick > 0) listState.animateScrollToItem(0) }
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottom = LocalChromeBottomPadding.current
    val wideHome = com.volna.music.ui.LocalWideRows.current

    PullToRefreshBox(isRefreshing = ui.refreshing, onRefresh = onRefresh, modifier = modifier) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(top = top, bottom = bottom + 24.dp),
            verticalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            item(key = "top") {
                Box(Modifier.cascadeIn("home/top", 0)) {
                    HomeTopBar(ui.userName, ui.isGuest, ui.tab, onTab, onProfile, onNewPlaylist, onSettings)
                }
            }
            if (wideHome) {
                // desktop, широкое окно: «Моя волна» слева, справа месяц и быстрые разделы
                item(key = "heroRow") {
                    androidx.compose.foundation.layout.Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Box(Modifier.weight(1.7f)) { WaveHero(wave, onWavePlay, onWaveSettings, Modifier) }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            if (month != null) com.volna.music.ui.screens.stats.MonthCard(month, onOpenStats, Modifier)
                            QuickAccessGrid(onQuick)
                        }
                    }
                }
            } else {
                item(key = "hero") {
                    Box(Modifier.cascadeIn("home/hero", 1)) {
                        WaveHero(
                            wave, onWavePlay, onWaveSettings,
                            Modifier.padding(horizontal = 16.dp).heroParallax(listState),
                        )
                    }
                }
                item(key = "quick") { Box(Modifier.cascadeIn("home/quick", 2)) { QuickAccess(onQuick) } }
                if (month != null) item(key = "month") {
                    com.volna.music.ui.screens.stats.MonthCard(month, onOpenStats, Modifier.padding(horizontal = 16.dp).cascadeIn("home/month", 3))
                }
            }

            when (ui.tab) {
                HomeTab.ForYou -> forYouItems(ui.forYou, actions, onRetry)
                HomeTab.Mood -> moodItems(ui.trends, onRetry, onMood)
                HomeTab.Trends -> trendsItems(ui.trends, actions, onRetry)
            }
        }
    }
}

private fun Modifier.heroParallax(state: LazyListState): Modifier = graphicsLayer {
    val info = state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "hero" }
    if (info != null && info.offset < 0) {
        translationY = -info.offset * 0.35f
        alpha = (1f + info.offset / (info.size * 1.2f)).coerceIn(0f, 1f)
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.forYouItems(
    load: Load<List<Section>>, actions: ItemActions, onRetry: () -> Unit,
) {
    when (load) {
        Load.Loading -> items(3) { ShelfSkeleton() }
        is Load.Error -> item { ErrorState(load.message, onRetry) }
        is Load.Ready -> itemsIndexed(load.data, key = { _, it -> it.title + it.subtitle }) { i, it ->
            Shelf(it, actions, Modifier.cascadeIn("home/shelf/${it.title}", i + 3))
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.moodItems(
    load: Load<TrendsData>, onRetry: () -> Unit,
    onMood: (com.volna.music.domain.model.MoodCategory) -> Unit,
) {
    when (load) {
        Load.Loading -> items(2) { ShelfSkeleton() }
        is Load.Error -> item { ErrorState(load.message, onRetry) }
        is Load.Ready -> {
            if (load.data.moods.isNotEmpty()) item(key = "moods") {
                Column(Modifier.cascadeIn("home/moods", 3)) {
                    SectionHeader("Настроения и жанры", subtitle = "Выберите по вкусу")
                    Spacer(Modifier.height(14.dp))
                    MoodGrid(load.data.moods.take(12), onMood, Modifier.padding(horizontal = 16.dp))
                }
            } else item { EmptyState(Icons.Rounded.LibraryMusic, "Пока пусто", "Настроений нет — загляните позже") }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.trendsItems(
    load: Load<TrendsData>, actions: ItemActions, onRetry: () -> Unit,
) {
    when (load) {
        Load.Loading -> items(3) { ShelfSkeleton() }
        is Load.Error -> item { ErrorState(load.message, onRetry) }
        is Load.Ready -> {
            itemsIndexed(load.data.sections, key = { _, it -> "t_" + it.title }) { i, it ->
                Shelf(it, actions, Modifier.cascadeIn("home/trend/${it.title}", i + 3))
            }
            if (load.data.sections.isEmpty()) {
                item { EmptyState(Icons.Rounded.LibraryMusic, "Пока пусто", "Трендов нет — загляните позже") }
            }
        }
    }
}

@Composable
fun MoodGrid(moods: List<com.volna.music.domain.model.MoodCategory>, onClick: (com.volna.music.domain.model.MoodCategory) -> Unit, modifier: Modifier = Modifier) {
    val tiles = MaterialTheme.volna.genreTiles
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val cols = if (com.volna.music.ui.LocalWideRows.current) 4 else 2
        moods.chunked(cols).forEachIndexed { row, pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                pair.forEachIndexed { i, m ->
                    val color = m.color?.let { androidx.compose.ui.graphics.Color(it.toInt() or 0xFF000000.toInt()) } ?: tiles[(row * cols + i) % tiles.size]
                    GenreTile(m.title, color, { onClick(m) }, Modifier.weight(1f))
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun HomeTopBar(
    name: String?, guest: Boolean, tab: HomeTab, onTab: (HomeTab) -> Unit,
    onProfile: () -> Unit, onNewPlaylist: () -> Unit, onSettings: () -> Unit,
) {
    Column {
    com.volna.music.ui.season.SeasonGarland()
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // на desktop аватар и шестерёнка уже есть в боковой панели
        val desktop = com.volna.music.ui.LocalDesktopUi.current
        if (!desktop) {
        Box {
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(brandBrush())
                .semantics { contentDescription = "Профиль" }.clickable(onClick = onProfile),
            contentAlignment = Alignment.Center,
        ) {
            if (name != null) Text(name.take(1).uppercase(), style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold), color = Color(0xFF06141A))
            else Icon(Icons.Rounded.Person, null, tint = Color(0xFF06141A))
        }
        com.volna.music.ui.season.SeasonHat(Modifier.offset((-7).dp, (-9).dp))
        }
        Spacer(Modifier.width(8.dp))
        }
        Row(
            Modifier.weight(1f).fadeEdge(end = 36.dp).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            HomeTab.entries.forEachIndexed { i, t -> PillChip(t.title, t == tab, { onTab(t) }, Modifier.cascadeIn("home/chip/$i", i + 1, shiftDp = 0f), height = 40.dp) }
        }
        Spacer(Modifier.width(8.dp))
        GlassCapsule(Modifier.height(44.dp)) {
            Icon(
                Icons.Rounded.Add, "Новый плейлист", Modifier.size(40.dp).clip(CircleShape).clickable(onClick = onNewPlaylist).padding(9.dp),
                tint = glassContentColor,
            )
            if (!desktop) Icon(
                Icons.Rounded.Settings, "Настройки", Modifier.size(40.dp).clip(CircleShape).clickable(onClick = onSettings).padding(9.dp),
                tint = glassContentColor,
            )
        }
    }
    }
}

@Composable
private fun QuickAccess(onClick: (QuickTarget) -> Unit) {
    LazyRow(
        Modifier.fadeEdge(end = 32.dp),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        itemsIndexed(QuickTarget.entries.filter { it != QuickTarget.Downloads || com.volna.music.ui.Features.downloads }) { i, t ->
            Row(
                Modifier.cascadeIn("home/quickItem/$i", i + 2, shiftDp = 0f).height(52.dp).glass(CircleShape, density = 0.45f).clickableScale { onClick(t) }.padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    t.icon, null, Modifier.size(20.dp),
                    tint = if (t == QuickTarget.Liked) MaterialTheme.volna.like else MaterialTheme.volna.accentText,
                )
                Spacer(Modifier.width(10.dp))
                Text(t.label, style = MaterialTheme.typography.titleSmall, maxLines = 1)
            }
        }
    }
}

/** Быстрые разделы сеткой 2 в ряд (широкое окно desktop). */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun QuickAccessGrid(onClick: (QuickTarget) -> Unit) {
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        QuickTarget.entries.filter { it != QuickTarget.Downloads || com.volna.music.ui.Features.downloads }.forEach { t ->
            Row(
                Modifier.height(48.dp).glass(CircleShape, density = 0.45f).clickableScale { onClick(t) }.padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(t.icon, null, Modifier.size(20.dp), tint = if (t == QuickTarget.Liked) MaterialTheme.volna.like else MaterialTheme.volna.accentText)
                Spacer(Modifier.width(10.dp))
                Text(t.label, style = MaterialTheme.typography.titleSmall, maxLines = 1)
            }
        }
    }
}
