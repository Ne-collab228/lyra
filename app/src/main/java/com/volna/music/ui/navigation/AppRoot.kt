package com.volna.music.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.volna.music.ui.components.Cover
import com.volna.music.ui.components.LocalCoverAccent
import com.volna.music.ui.components.stageOf
import com.volna.music.ui.components.toAccent
import com.volna.music.ui.screens.player.fullPlayerCoverHeight
import com.volna.music.ui.theme.LocalMotionEnabled
import com.volna.music.ui.theme.Motion
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.draw.drawBehind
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
import androidx.compose.animation.scaleIn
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
import com.volna.music.player.clip.ClipBackdrop
import com.volna.music.player.clip.ClipVideo
import com.volna.music.player.clip.ClipViewModel
import com.volna.music.player.clip.rememberClipReveal
import com.volna.music.player.clip.screensAlpha
import com.volna.music.ui.components.LocalClipReveal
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
import com.volna.music.ui.components.ArtistPickerHost
import com.volna.music.ui.screens.album.AlbumScreen
import com.volna.music.ui.screens.artist.ArtistScreen
import com.volna.music.ui.screens.artist.ArtistTracksScreen
import com.volna.music.ui.screens.browse.BrowseScreen
import com.volna.music.ui.screens.collection.CollectionScreen
import com.volna.music.ui.screens.collection.LikedScreen
import com.volna.music.ui.screens.diagnostics.DiagnosticsScreen
import com.volna.music.ui.screens.home.HomeScreen
import com.volna.music.ui.screens.login.LoginScreen
import com.volna.music.ui.screens.onboarding.LocalOpenTour
import com.volna.music.ui.screens.onboarding.OnboardingScreen
import com.volna.music.ui.screens.onboarding.TourScreen
import com.volna.music.ui.screens.onboarding.shouldShowTour
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.viewModelScope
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
    private val settingsRepo: SettingsRepository,
    val coordinator: UiCoordinator,
    network: com.volna.music.domain.NetworkMonitor,
) : ViewModel() {
    val settings: StateFlow<AppSettings> = settingsRepo.settings
    val settingsLoaded: StateFlow<Boolean> = settingsRepo.loaded
    val isOnline: StateFlow<Boolean> = network.isOnline

    /** Приложение открыто по ссылке или из уведомления: знакомство не должно это перекрывать (см. shouldShowTour). */
    var tourDeferred by mutableStateOf(false)

    fun finishTour() {
        if (!settings.value.tourDone) viewModelScope.launch { settingsRepo.update { it.copy(tourDone = true) } }
    }
}

@Composable
fun AppRoot(vm: RootViewModel = hiltViewModel()) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val loaded by vm.settingsLoaded.collectAsStateWithLifecycle()
    VolnaTheme(settings.theme, festive = settings.newYear) {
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
    val settings by vm.settings.collectAsStateWithLifecycle()
    var tourRequested by rememberSaveable { mutableStateOf(false) }
    val showTour = tourRequested || shouldShowTour(settings, vm.tourDeferred)
    com.volna.music.ui.components.NotificationPermissionPrompt(ready = !showOnboarding && !showTour && (hasTrack || downloadStarted))
    val backdrop = rememberBackdrop()
    val scope = rememberCoroutineScope()
    val expansion = remember { Animatable(0f) }
    val snackbar = remember { SnackbarHostState() }
    val online by vm.isOnline.collectAsStateWithLifecycle()
    val density = LocalDensity.current

    val motion = LocalMotionEnabled.current
    val expanded by remember { derivedStateOf { expansion.value > 0.001f } }
    val coveredByPlayer by remember { derivedStateOf { expansion.value >= 0.999f } }
    fun expand(velocity: Float = 0f) {
        scope.launch { if (motion) expansion.animateTo(1f, Motion.playerOpen(), velocity) else expansion.snapTo(1f) }
    }
    fun collapse(velocity: Float = 0f) {
        scope.launch { if (motion) expansion.animateTo(0f, Motion.playerClose(), velocity) else expansion.snapTo(0f) }
    }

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
    val coverAccent = if (currentTrack == null) null else palette.toAccent()
    val isDark = MaterialTheme.volna.isDark

    // Клип играющего трека на фоне вместо градиента: под экранами (кроме светлой темы) и под раскрытым плеером.
    val clipVm: ClipViewModel = hiltViewModel()
    // «Волна» и вход рисуют свой сплошной фон — под ними видео не нужно
    val clipUnderScreens = isDark && !showOnboarding && nav.top != Route.Wave && nav.top != Route.Login
    val clip = rememberClipReveal(clipVm.controller, surfaceVisible = expanded || clipUnderScreens)
    val clipOn by remember(clip) { derivedStateOf { clip.value() > 0f } }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val heightPx = with(density) { maxHeight.toPx() }

        CompositionLocalProvider(
            LocalNavigator provides navigator,
            LocalChromeBottomPadding provides bottomPadding,
            LocalReselectTick provides nav.reselectTick,
            LocalCoverAccent provides coverAccent,
            LocalOpenTour provides { tourRequested = true },
        ) {
            // слой клипа — ниже всего, вне источника стекла: видео не размывается и не перезаписывается
            if (clip.needed) {
                ClipBackdrop(clip.value, { expansion.value }, underScreens = isDark) { ClipVideo(clipVm.controller) }
            }
            // Источник для размытия под стеклом навигации и мини-плеера: фон + контент экрана.
            // Стекло внутри самого контента слой не читает (иначе слой рисовался бы сам в себя).
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = screensAlpha(clip.value(), expansion.value) }.backdropSource(backdrop)) {
                if (isDark) AuraBackground(auraColors, Modifier.fillMaxSize(), reveal = clip.value, snow = !coveredByPlayer)
                if (!isDark && !coveredByPlayer) com.volna.music.ui.season.SeasonSnow()
                NavContent(nav, Modifier.fillMaxSize())
                if (chromeVisible) BottomChromeScrim(bottomPadding)
            }

            // поверх клипа стекло не размывает фон (видео в слой не попадает), а берёт плотную заливку
            CompositionLocalProvider(LocalBackdrop provides backdrop.takeUnless { clipOn }) {
            Column(Modifier.align(Alignment.BottomCenter).graphicsLayer { alpha = screensAlpha(clip.value(), expansion.value) }) {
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
                    visible = miniVisible,
                    enter = fadeIn(tween(Motion.Short)) + expandVertically(tween(Motion.Medium, easing = Motion.Emphasized)),
                    exit = fadeOut(tween(Motion.Fast)) + shrinkVertically(tween(Motion.Short, easing = Motion.Emphasized)),
                ) {
                    // мини-плеер остаётся в раскладке и просто растворяется, пока раскрывается плеер
                    MiniPlayerHost(
                        playerVm, { expand() },
                        Modifier.padding(bottom = Dimens.MiniPlayerGap).graphicsLayer { alpha = 1f - stageOf(expansion.value, 0f, 0.3f) },
                        scrollTitle = !expanded,
                    )
                }
                AnimatedVisibility(
                    visible = chromeVisible,
                    enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically(),
                ) {
                    VolnaNavigationBar(
                        nav.tab, nav::select,
                        onWave = { if (!wave.active) waveVm.playPause(); nav.push(Route.Wave) },
                        waveActive = wave.active,
                    )
                }
            }
            }
        }

        if (expanded) {
            PlayerSheetLayer(
                expansion = expansion, navInset = navInset, track = currentTrack, motion = motion,
                onExpand = { expand(it) }, onCollapse = { collapse(it) }, clipReveal = clip.value,
            ) { exp, coverAlpha ->
                CompositionLocalProvider(LocalClipReveal provides clip.value) {
                    FullPlayer(onCollapse = { collapse() }, vm = playerVm, expansion = exp, coverAlpha = coverAlpha)
                }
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

        // выбор артистов — после знакомства
        if (showOnboarding && !showTour) {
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
    BackHandler(enabled = expanded) { collapse() }

    TrackMenuHost()
    ArtistPickerHost(coordinator)
    val prompt by coordinator.downloadPrompt.collectAsStateWithLifecycle()
    prompt?.let {
        DownloadQualityDialog(it.tracks, it.title, onConfirm = coordinator::confirmDownload, onDismiss = coordinator::dismissDownloadPrompt)
    }

    // Последним: поверх всего, и его «назад» главнее остальных.
    if (showTour) {
        TourScreen(fromSettings = tourRequested, onClose = { vm.finishTour(); tourRequested = false })
    }
    com.volna.music.ui.season.LaunchPrompts(busy = showTour || showOnboarding || expanded || nav.top == Route.Wave || nav.top == Route.Login, deferred = vm.tourDeferred)
}

@Composable
private fun WindowInsets.asPaddingValuesBottom(): androidx.compose.ui.unit.Dp =
    with(LocalDensity.current) { getBottom(this).toDp() }

@Composable
private fun MiniPlayerHost(vm: PlayerViewModel, onExpand: () -> Unit, modifier: Modifier = Modifier, scrollTitle: Boolean = true) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    MiniPlayer(
        ui = ui, onExpand = onExpand, onPlayPause = vm::playPause, onNext = vm::next, onPrevious = vm::previous,
        onLike = vm::toggleLike, modifier = modifier, scrollTitle = scrollTitle,
    )
}

@Composable
private fun NavContent(nav: AppNavState, modifier: Modifier = Modifier) {
    val holder = rememberSaveableStateHolder()
    val key = ScreenKey(nav.tab, nav.depth, nav.top)
    val motion = LocalMotionEnabled.current
    val ease = Motion.Emphasized
    AnimatedContent(
        targetState = key, modifier = modifier,
        transitionSpec = {
            val spec: ContentTransform = when {
                !motion -> EnterTransition.None togetherWith ExitTransition.None
                // вкладки: мягкое проявление с лёгким масштабом
                initialState.tab != targetState.tab ->
                    (fadeIn(tween(Motion.Medium, delayMillis = 60, easing = ease)) + scaleIn(tween(Motion.Medium, easing = ease), 0.97f)) togetherWith
                        fadeOut(tween(Motion.Fast))
                // вглубь: новый экран приезжает справа, старый чуть уходит влево
                targetState.depth > initialState.depth ->
                    (slideInHorizontally(tween(Motion.Medium, easing = ease)) { it / 4 } + fadeIn(tween(Motion.Short))) togetherWith
                        (slideOutHorizontally(tween(Motion.Medium, easing = ease)) { -it / 8 } + fadeOut(tween(Motion.Short)))
                else ->
                    (slideInHorizontally(tween(Motion.Medium, easing = ease)) { -it / 8 } + fadeIn(tween(Motion.Short))) togetherWith
                        (slideOutHorizontally(tween(Motion.Medium, easing = ease)) { it / 4 } + fadeOut(tween(Motion.Short)))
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
        is Route.ArtistTracks -> ArtistTracksScreen(r.id)
        is Route.Album -> AlbumScreen(r.id)
        is Route.Playlist -> PlaylistScreen(r.id)
        is Route.Browse -> BrowseScreen(r.browseId, r.params, r.title)
        Route.Liked -> LikedScreen()
        Route.Storage -> com.volna.music.ui.screens.storage.StorageScreen()
        Route.StorageDownloads -> com.volna.music.ui.screens.storage.StorageDownloadsScreen()
        Route.Stats -> com.volna.music.ui.screens.stats.StatsScreen()
        Route.Wave -> com.volna.music.ui.screens.wave.WaveScreen()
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
            Modifier.weight(1f).height(Dimens.NavBarHeight - Dimens.NavBarMargin - 4.dp).glass(CircleShape, density = 0.95f, onMedia = true).padding(5.dp),
        ) {
            NavItem(WaveIconHome, "Главная", selected == Tab.Home, Modifier.weight(1f)) { onSelect(Tab.Home) }
            NavItem(Icons.Rounded.Sensors, "Волна", waveActive, Modifier.weight(1f), onWave)
            NavItem(Icons.Rounded.LibraryMusic, "Коллекция", selected == Tab.Collection, Modifier.weight(1f)) { onSelect(Tab.Collection) }
        }
        Spacer(Modifier.width(10.dp))
        val selBrush = navSelBrush()
        val searchOn = selected == Tab.Search
        val searchSel by animateFloatAsState(if (searchOn) 1f else 0f, tween(Motion.Short, easing = Motion.Emphasized), label = "searchSel")
        val searchSource = remember { MutableInteractionSource() }
        val searchPressed by searchSource.collectIsPressedAsState()
        val searchPress by animateFloatAsState(if (searchPressed) Motion.PressScale else 1f, Motion.press(), label = "searchPress")
        Box(
            Modifier.size(Dimens.NavBarHeight - Dimens.NavBarMargin - 4.dp)
                .graphicsLayer { scaleX = searchPress; scaleY = searchPress }
                .glass(CircleShape, density = 0.95f, onMedia = true)
                .drawBehind { if (searchSel > 0.001f) drawRect(selBrush, alpha = searchSel) }
                .selectable(searchOn, role = Role.Tab, interactionSource = searchSource, indication = null) { onSelect(Tab.Search) }
                .semantics { contentDescription = "Поиск" },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Search, null, Modifier.size(26.dp), tint = if (searchOn) Color.White else MaterialTheme.volna.onMedia)
        }
    }
}

private val WaveIconHome: ImageVector get() = Icons.Rounded.Home

@Composable
private fun navSelBrush() = Brush.linearGradient(MaterialTheme.volna.brand.map { it.copy(alpha = 0.30f) })

@Composable
private fun NavItem(icon: ImageVector, label: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val sel by animateFloatAsState(if (on) 1f else 0f, tween(Motion.Short, easing = Motion.Emphasized), label = "navSel")
    val tint by animateColorAsState(if (on) Color.White else MaterialTheme.volna.onMediaVariant, tween(Motion.Short), label = "navTint")
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val press by animateFloatAsState(if (pressed) Motion.PressScale else 1f, Motion.press(), label = "navPress")
    val selBrush = navSelBrush()
    Column(
        modifier.fillMaxSize()
            .graphicsLayer { scaleX = press; scaleY = press }
            .clip(CircleShape)
            .drawBehind {
                if (sel > 0.001f) {
                    drawRect(selBrush, alpha = sel)
                    val inset = 0.5.dp.toPx()
                    drawRoundRect(
                        Color.White.copy(alpha = 0.22f * sel), Offset(inset, inset), Size(size.width - 2 * inset, size.height - 2 * inset),
                        CornerRadius(size.height / 2f), style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()),
                    )
                }
            }
            .selectable(on, role = Role.Tab, interactionSource = source, indication = null, onClick = onClick)
            .semantics { contentDescription = label },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, Modifier.size(24.dp).graphicsLayer { val s = 1f + 0.1f * sel; scaleX = s; scaleY = s }, tint = tint)
        Text(label, style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp), maxLines = 1, color = tint)
    }
}
