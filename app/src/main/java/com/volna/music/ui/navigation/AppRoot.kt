package com.volna.music.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.border
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import com.volna.music.ui.theme.Aura
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.compose.foundation.selection.selectable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.volna.music.domain.AppSettings
import com.volna.music.domain.SettingsRepository
import com.volna.music.ui.components.AuraBackground
import com.volna.music.ui.components.BottomChromeScrim
import com.volna.music.ui.components.BrandAura
import com.volna.music.ui.components.DownloadQualityDialog
import com.volna.music.ui.components.LocalBackdrop
import com.volna.music.ui.components.aura
import com.volna.music.ui.components.backdropSource
import com.volna.music.ui.components.glass
import com.volna.music.ui.components.rememberBackdrop
import com.volna.music.ui.components.rememberCoverPalette
import com.volna.music.ui.screens.home.WaveViewModel
import com.volna.music.ui.theme.volna
import com.volna.music.ui.components.LocalChromeBottomPadding
import com.volna.music.ui.components.LocalReselectTick
import com.volna.music.ui.components.TrackMenuHost
import com.volna.music.ui.screens.album.AlbumScreen
import com.volna.music.ui.screens.artist.ArtistScreen
import com.volna.music.ui.screens.browse.BrowseScreen
import com.volna.music.ui.screens.collection.CollectionScreen
import com.volna.music.ui.screens.collection.LikedScreen
import com.volna.music.ui.screens.diagnostics.DiagnosticsScreen
import com.volna.music.ui.screens.home.HomeScreen
import com.volna.music.ui.screens.login.LoginScreen
import com.volna.music.ui.screens.onboarding.OnboardingScreen
import com.volna.music.ui.screens.player.FullPlayer
import com.volna.music.ui.screens.player.MiniPlayer
import com.volna.music.ui.screens.player.PlayerViewModel
import com.volna.music.ui.screens.playlist.PlaylistScreen
import com.volna.music.ui.screens.search.SearchScreen
import com.volna.music.ui.screens.settings.SettingsScreen
import com.volna.music.ui.theme.Dimens
import com.volna.music.ui.theme.VolnaTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class RootViewModel @Inject constructor(
    settingsRepo: SettingsRepository,
    val coordinator: UiCoordinator,
    network: com.volna.music.domain.NetworkMonitor,
) : ViewModel() {
    val settings: StateFlow<AppSettings> = settingsRepo.settings
    val settingsLoaded: StateFlow<Boolean> = settingsRepo.loaded
    val isOnline: StateFlow<Boolean> = network.isOnline
}

@Composable
fun AppRoot(vm: RootViewModel = hiltViewModel()) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val loaded by vm.settingsLoaded.collectAsStateWithLifecycle()
    VolnaTheme(settings.theme) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            // Пока настройки читаются с диска (доли секунды), не показываем ни онбординг, ни тему по умолчанию.
            if (loaded) AppScaffold(vm, showOnboarding = !settings.onboardingDone)
        }
    }
}

private data class ScreenKey(val tab: Tab, val depth: Int, val route: Route?) {
    val id: String get() = "${tab.name}/$depth/${route ?: "root"}"
}

@Composable
fun AppScaffold(vm: RootViewModel, showOnboarding: Boolean) {
    val nav = rememberAppNavState()
    val coordinator = vm.coordinator
    val playerVm: PlayerViewModel = hiltViewModel()
    val waveVm: WaveViewModel = hiltViewModel()
    val wave by waveVm.ui.collectAsStateWithLifecycle()
    val hasTrack by playerVm.hasTrack.collectAsStateWithLifecycle()
    val currentTrack by playerVm.currentTrack.collectAsStateWithLifecycle()
    val downloadStarted by coordinator.downloadStarted.collectAsStateWithLifecycle()
    com.volna.music.ui.components.NotificationPermissionPrompt(ready = !showOnboarding && (hasTrack || downloadStarted))
    val backdrop = rememberBackdrop()
    val scope = rememberCoroutineScope()
    val expansion = remember { Animatable(0f) }
    val snackbar = remember { SnackbarHostState() }
    val online by vm.isOnline.collectAsStateWithLifecycle()
    val density = LocalDensity.current

    fun expand() { scope.launch { expansion.animateTo(1f, spring(dampingRatio = 0.85f, stiffness = 380f)) } }
    fun collapse() { scope.launch { expansion.animateTo(0f, spring(dampingRatio = 0.9f, stiffness = 420f)) } }

    val navigator = remember(nav) {
        Navigator(
            push = nav::push, selectTab = nav::select, back = { nav.back() },
            openPlayer = { expand() },
        )
    }

    LaunchedEffect(coordinator) {
        launch { coordinator.navCommands.collect { r -> nav.push(r); collapse() } }
        launch {
            coordinator.messages.collect { m ->
                snackbar.currentSnackbarData?.dismiss()
                val result = snackbar.showSnackbar(
                    m.text, m.actionLabel, duration = if (m.actionLabel != null) SnackbarDuration.Long else SnackbarDuration.Short,
                )
                if (result == SnackbarResult.ActionPerformed) m.onAction?.invoke()
            }
        }
    }

    val chromeVisible = !nav.hidesChrome
    val miniVisible = hasTrack && chromeVisible
    val navInset = WindowInsets.navigationBars.asPaddingValuesBottom()
    val bottomPadding = (if (chromeVisible) Dimens.NavBarHeight + navInset else navInset) +
        (if (miniVisible) Dimens.MiniPlayerHeight + Dimens.MiniPlayerGap else 0.dp)
    val palette = rememberCoverPalette(currentTrack?.thumbnailUrl, currentTrack?.title ?: "lyra")
    val auraColors = if (currentTrack == null) BrandAura else listOf(palette.dominant.aura(), palette.vibrant.aura(), BrandAura[2])
    val isDark = MaterialTheme.volna.isDark

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val heightPx = with(density) { maxHeight.toPx() }

        CompositionLocalProvider(
            LocalNavigator provides navigator,
            LocalChromeBottomPadding provides bottomPadding,
            LocalReselectTick provides nav.reselectTick,
        ) {
            // Источник для размытия под стеклом навигации и мини-плеера: фон + контент экрана.
            // Стекло внутри самого контента слой не читает (иначе слой рисовался бы сам в себя).
            Box(Modifier.fillMaxSize().backdropSource(backdrop)) {
                if (isDark) AuraBackground(auraColors, Modifier.fillMaxSize())
                NavContent(nav, Modifier.fillMaxSize())
                if (chromeVisible) BottomChromeScrim(bottomPadding)
            }

            CompositionLocalProvider(LocalBackdrop provides backdrop) {
            Column(Modifier.align(Alignment.BottomCenter)) {
        AnimatedVisibility(
            visible = !online && chromeVisible,
            enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically(),
        ) {
            Row(
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.errorContainer)
                    .clickable {
                        coordinator.requestCollection(CollectionTab.Downloads)
                        nav.select(Tab.Collection)
                    }
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Нет сети · доступно только скачанное", style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.weight(1f),
                )
                Text("Открыть", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }

                AnimatedVisibility(
                    visible = miniVisible && expansion.value < 0.98f,
                    enter = fadeIn(tween(200)) + expandVertically(tween(250)),
                    exit = fadeOut(tween(150)) + shrinkVertically(tween(200)),
                ) {
                    MiniPlayerHost(playerVm, ::expand, Modifier.padding(bottom = Dimens.MiniPlayerGap))
                }
                AnimatedVisibility(
                    visible = chromeVisible,
                    enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically(),
                ) {
                    VolnaNavigationBar(
                        nav.tab, nav::select,
                        onWave = { if (wave.active) expand() else waveVm.playPause() },
                        waveActive = wave.active,
                    )
                }
            }
            }
        }

        // Полноэкранный плеер
        if (expansion.value > 0.001f) {
            val dragState = rememberDraggableState { delta ->
                scope.launch { expansion.snapTo((expansion.value - delta / heightPx).coerceIn(0f, 1f)) }
            }
            Box(
                Modifier.fillMaxSize()
                    .graphicsLayer { translationY = (1f - expansion.value) * heightPx }
                    .draggable(
                        dragState, Orientation.Vertical,
                        onDragStopped = { v ->
                            val threshold = with(density) { 800.dp.toPx() }
                            if (v > threshold || (v > -threshold && expansion.value < 0.75f)) collapse() else expand()
                        },
                    )
                    .background(MaterialTheme.colorScheme.background),
            ) {
                FullPlayer(onCollapse = ::collapse, vm = playerVm)
            }
        }

        SnackbarHost(
            snackbar,
            Modifier.align(Alignment.BottomCenter).padding(bottom = bottomPadding + 8.dp, start = 8.dp, end = 8.dp),
        ) { data ->
            Snackbar(
                data, shape = MaterialTheme.shapes.medium,
                containerColor = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                actionColor = MaterialTheme.colorScheme.inversePrimary,
            )
        }

        if (showOnboarding) {
            var login by remember { mutableStateOf(false) }
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                if (login) {
                    Box(Modifier.fillMaxSize().systemBarsPadding()) { LoginScreen(onDone = { login = false }) }
                    BackHandler { login = false }
                } else {
                    OnboardingScreen(onFinished = {}, onLogin = { login = true })
                }
            }
        }
    }

    // Порядок важен: последний включённый BackHandler обрабатывает «назад» первым.
    BackHandler(enabled = nav.canGoBack()) { nav.back() }
    BackHandler(enabled = expansion.value > 0.5f) { collapse() }

    TrackMenuHost()
    val prompt by coordinator.downloadPrompt.collectAsStateWithLifecycle()
    prompt?.let {
        DownloadQualityDialog(it.tracks, it.title, onConfirm = coordinator::confirmDownload, onDismiss = coordinator::dismissDownloadPrompt)
    }
}

@Composable
private fun WindowInsets.asPaddingValuesBottom(): androidx.compose.ui.unit.Dp =
    with(LocalDensity.current) { getBottom(this).toDp() }

@Composable
private fun MiniPlayerHost(vm: PlayerViewModel, onExpand: () -> Unit, modifier: Modifier = Modifier) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    MiniPlayer(
        ui = ui, onExpand = onExpand, onPlayPause = vm::playPause, onNext = vm::next, onPrevious = vm::previous,
        onLike = vm::toggleLike, modifier = modifier,
    )
}

@Composable
private fun NavContent(nav: AppNavState, modifier: Modifier = Modifier) {
    val holder = rememberSaveableStateHolder()
    val key = ScreenKey(nav.tab, nav.depth, nav.top)
    AnimatedContent(
        targetState = key, modifier = modifier,
        transitionSpec = {
            val spec: ContentTransform = when {
                initialState.tab != targetState.tab ->
                    fadeIn(tween(200, easing = FastOutSlowInEasing)) togetherWith fadeOut(tween(120))
                targetState.depth > initialState.depth ->
                    (slideInHorizontally(tween(260, easing = FastOutSlowInEasing)) { it / 5 } + fadeIn(tween(220))) togetherWith
                        (slideOutHorizontally(tween(260, easing = FastOutSlowInEasing)) { -it / 8 } + fadeOut(tween(160)))
                else ->
                    (slideInHorizontally(tween(260, easing = FastOutSlowInEasing)) { -it / 8 } + fadeIn(tween(220))) togetherWith
                        (slideOutHorizontally(tween(260, easing = FastOutSlowInEasing)) { it / 5 } + fadeOut(tween(160)))
            }
            spec.apply { targetContentZIndex = if (targetState.depth >= initialState.depth) 1f else 0f }
        },
        label = "nav",
    ) { k ->
        holder.SaveableStateProvider(k.id) {
            Box(Modifier.fillMaxSize()) { Screen(k, nav) }
        }
    }
}

@Composable
private fun Screen(k: ScreenKey, nav: AppNavState) {
    when (val r = k.route) {
        null -> when (k.tab) {
            Tab.Home -> HomeScreen()
            Tab.Search -> SearchScreen()
            Tab.Collection -> CollectionScreen()
            Tab.Profile -> SettingsScreen()
        }
        is Route.Artist -> ArtistScreen(r.id)
        is Route.Album -> AlbumScreen(r.id)
        is Route.Playlist -> PlaylistScreen(r.id)
        is Route.Browse -> BrowseScreen(r.browseId, r.params, r.title)
        Route.Liked -> LikedScreen()
        Route.Login -> Box(Modifier.fillMaxSize().systemBarsPadding()) { LoginScreen(onDone = { nav.back() }) }
        Route.Diagnostics -> Box(Modifier.fillMaxSize().systemBarsPadding()) { DiagnosticsScreen(onBack = { nav.back() }) }
    }
}

// ───────────── Нижнее меню ─────────────

/**
 * Плавающая нижняя навигация: стеклянная капсула (Главная, Волна, Коллекция) и отдельная круглая
 * кнопка поиска справа.
 */
@Composable
fun VolnaNavigationBar(
    selected: Tab,
    onSelect: (Tab) -> Unit,
    modifier: Modifier = Modifier,
    onWave: () -> Unit = {},
    waveActive: Boolean = false,
) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 4.dp, bottom = Dimens.NavBarMargin)
            .windowInsetsPadding(WindowInsets.navigationBars),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).height(Dimens.NavBarHeight - Dimens.NavBarMargin - 4.dp).glass(CircleShape, density = 0.95f).padding(5.dp),
        ) {
            NavItem(WaveIconHome, "Главная", selected == Tab.Home, Modifier.weight(1f)) { onSelect(Tab.Home) }
            NavItem(Icons.Rounded.Sensors, "Волна", waveActive, Modifier.weight(1f), onWave)
            NavItem(Icons.Rounded.LibraryMusic, "Коллекция", selected == Tab.Collection, Modifier.weight(1f)) { onSelect(Tab.Collection) }
        }
        Spacer(Modifier.width(10.dp))
        val searchOn = selected == Tab.Search
        Box(
            Modifier.size(Dimens.NavBarHeight - Dimens.NavBarMargin - 4.dp).glass(CircleShape, density = 0.95f)
                .then(if (searchOn) Modifier.background(Brush.linearGradient(Aura.Brand.map { c -> c.copy(alpha = 0.30f) }), CircleShape) else Modifier)
                .selectable(searchOn, role = Role.Tab, interactionSource = remember { MutableInteractionSource() }, indication = null) { onSelect(Tab.Search) }
                .semantics { contentDescription = "Поиск" },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Search, null, Modifier.size(26.dp), tint = if (searchOn) Color.White else MaterialTheme.volna.onMedia)
        }
    }
}

private val WaveIconHome: ImageVector get() = Icons.Rounded.Home

@Composable
private fun NavItem(icon: ImageVector, label: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier.fillMaxSize().clip(CircleShape)
            .then(
                if (on) Modifier.background(Brush.linearGradient(Aura.Brand.map { it.copy(alpha = 0.30f) }), CircleShape)
                    .border(1.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                else Modifier,
            )
            .selectable(on, role = Role.Tab, interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .semantics { contentDescription = label },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, Modifier.size(24.dp), tint = if (on) Color.White else MaterialTheme.volna.onMediaVariant)
        Text(
            label, style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp), maxLines = 1,
            color = if (on) Color.White else MaterialTheme.volna.onMediaVariant,
        )
    }
}
