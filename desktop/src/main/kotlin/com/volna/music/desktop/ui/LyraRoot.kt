package com.volna.music.desktop.ui

import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.volna.music.desktop.di.AppContainer
import com.volna.music.desktop.di.LocalServiceRegistry
import com.volna.music.domain.AppSettings
import com.volna.music.domain.SettingsRepository
import com.volna.music.ui.components.ArtistPickerHost
import com.volna.music.ui.components.AuraBackground
import com.volna.music.ui.components.BrandAura
import com.volna.music.ui.components.LocalBackdrop
import com.volna.music.ui.components.LocalChromeBottomPadding
import com.volna.music.ui.components.LocalCoverAccent
import com.volna.music.ui.components.LocalReselectTick
import com.volna.music.ui.components.TrackMenuHost
import com.volna.music.ui.components.aura
import com.volna.music.ui.components.backdropSource
import com.volna.music.ui.components.rememberBackdrop
import com.volna.music.ui.components.rememberCoverPalette
import com.volna.music.ui.components.toAccent
import com.volna.music.ui.navigation.AppNavState
import com.volna.music.ui.navigation.LocalNavigator
import com.volna.music.ui.navigation.Navigator
import com.volna.music.ui.navigation.Route
import com.volna.music.ui.navigation.Tab
import com.volna.music.ui.navigation.UiCoordinator
import com.volna.music.ui.navigation.rememberAppNavState
import com.volna.music.ui.screens.album.AlbumScreen
import com.volna.music.ui.screens.artist.ArtistScreen
import com.volna.music.ui.screens.artist.ArtistTracksScreen
import com.volna.music.ui.screens.browse.BrowseScreen
import com.volna.music.ui.screens.collection.CollectionScreen
import com.volna.music.ui.screens.collection.LikedScreen
import com.volna.music.ui.screens.home.HomeScreen
import com.volna.music.ui.screens.home.WaveViewModel
import com.volna.music.ui.screens.onboarding.LocalOpenTour
import com.volna.music.ui.screens.onboarding.OnboardingScreen
import com.volna.music.ui.screens.onboarding.TourScreen
import com.volna.music.ui.screens.onboarding.shouldShowTour
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.viewModelScope
import com.volna.music.ui.screens.player.FullPlayer
import com.volna.music.ui.screens.player.PlayerViewModel
import com.volna.music.ui.screens.playlist.PlaylistScreen
import com.volna.music.ui.screens.search.SearchScreen
import com.volna.music.ui.theme.Motion
import com.volna.music.ui.theme.VolnaTheme
import com.volna.music.ui.theme.volna
import kotlinx.coroutines.flow.StateFlow
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.isBackPressed

/** Состояние корня для общих ViewModel-механизмов (настройки и координатор интерфейса). */
class DesktopRootViewModel @Inject constructor(
    private val settingsRepo: SettingsRepository,
    val coordinator: UiCoordinator,
    network: com.volna.music.domain.NetworkMonitor,
) : ViewModel() {
    val settings: StateFlow<AppSettings> = settingsRepo.settings
    val settingsLoaded: StateFlow<Boolean> = settingsRepo.loaded
    val isOnline: StateFlow<Boolean> = network.isOnline

    fun finishTour() {
        if (!settings.value.tourDone) viewModelScope.launch { settingsRepo.update { it.copy(tourDone = true) } }
    }
}

/** Жизненный цикл окна для общего кода экранов: RESUMED, пока окно видно, иначе CREATED. */
private class WindowLifecycleOwner : androidx.lifecycle.LifecycleOwner {
    private val registry = androidx.lifecycle.LifecycleRegistry.createUnsafe(this)
    override val lifecycle: androidx.lifecycle.Lifecycle get() = registry
    init { registry.currentState = androidx.lifecycle.Lifecycle.State.RESUMED }
    fun setActive(active: Boolean) {
        registry.currentState = if (active) androidx.lifecycle.Lifecycle.State.RESUMED else androidx.lifecycle.Lifecycle.State.CREATED
    }
}

private class ScreenStoreOwner : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
}

/** Хранилища ViewModel экранов стека: свой на каждый экран, очищается, когда экран вышел из стека «назад». */
private class ScreenStores {
    private val owners = HashMap<String, ScreenStoreOwner>()
    fun ownerFor(id: String): ViewModelStoreOwner = owners.getOrPut(id) { ScreenStoreOwner() }
    fun retain(alive: Set<String>): List<String> = owners.keys.filter { it !in alive }
    fun clear(id: String) {
        val o = owners.remove(id) ?: return
        val n = o.viewModelStore.keys().size
        o.viewModelStore.clear()
        com.volna.music.desktop.log.AppLog.i("Lyra", "ViewModel экрана очищены: $id ($n), осталось экранов с хранилищем: ${owners.size}")
    }
    fun has(id: String) = id in owners
}

private class WindowViewModelStoreOwner : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
}

/** Корень интерфейса: подключает «Hilt», контекст, «назад», тему и каркас окна. */
@Composable
fun LyraRoot(
    container: AppContainer, back: BackDispatcher, windowActive: Boolean = true,
    /** Цвета темы для того, что вне Compose: тёмная ли она, фон (заголовок окна) и цвет у нижнего края окна. */
    onThemeColors: (dark: Boolean, background: Color, bottomEdge: Color) -> Unit = { _, _, _ -> },
) {
    val owner = remember { WindowViewModelStoreOwner() }
    LaunchedEffect(windowActive) { container.clips.setWindowActive(windowActive) }
    // Жизненный цикл окна: свёрнутое или спрятанное в трей окно = «в фоне» (CREATED), и бесконечные анимации
    // (LivePhase, WaveBackground, WaveHeroBackground, логотип «Волны») не просят кадры.
    val lifecycleOwner = remember { WindowLifecycleOwner() }
    LaunchedEffect(windowActive) { lifecycleOwner.setActive(windowActive) }
    CompositionLocalProvider(
        LocalLifecycleOwner provides lifecycleOwner,
        LocalServiceRegistry provides container.registry,
        LocalContext provides container.context,
        LocalViewModelStoreOwner provides owner,
        LocalBackDispatcher provides back,
        LocalDesktopContainer provides container,
    ) {
        val vm: DesktopRootViewModel = hiltViewModel()
        val settings by vm.settings.collectAsStateWithLifecycle()
        val loaded by vm.settingsLoaded.collectAsStateWithLifecycle()
        VolnaTheme(settings.theme, festive = settings.newYear) {
            val dark = MaterialTheme.volna.isDark
            val background = MaterialTheme.colorScheme.background
            // DisposableEffect выполняется сразу при применении композиции, то есть ещё до показа окна
            // нижний край окна — панель плеера (см. PlayerBar): в тёмных темах это полупрозрачный чёрный поверх фона
            // когда панели нет («Волна», вход, онбординг), каркас сообщает цвет экрана, который доходит до низа
            var bareBottom by remember { mutableStateOf<Color?>(null) }
            // Цвета темы читаются только безусловно. Обращение к MaterialTheme в ветке после «?:» меняло структуру
            // композиции, когда ветка переставала выполняться: каркас пересоздавался, стек экранов терялся
            // (в 0.1.3–0.1.4 «Войти» и «Волна» сразу возвращали на главную). Проверка: NavigationKeptTest.
            val barColor = MaterialTheme.colorScheme.surfaceContainer
            val bottomEdge = bareBottom ?: if (dark) Color.Black.copy(alpha = 0.55f).compositeOver(background) else barColor
            DisposableEffect(dark, background, bottomEdge) { onThemeColors(dark, background, bottomEdge); onDispose {} }
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                if (loaded) Scaffold(vm, showOnboarding = !settings.onboardingDone, onBareBottom = { bareBottom = it })
            }
        }
    }
}

/** Только для проверок: сообщает стек навигации каркаса после каждой его перекомпоновки. */
internal object NavProbe {
    @Volatile var listener: ((AppNavState) -> Unit)? = null
}

val LocalDesktopContainer = androidx.compose.runtime.staticCompositionLocalOf<AppContainer> { error("нет AppContainer") }

private data class ScreenKey(val tab: Tab, val depth: Int, val route: Route?) {
    val id: String get() = "${tab.name}/$depth/${route ?: "root"}"
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun Scaffold(vm: DesktopRootViewModel, showOnboarding: Boolean, onBareBottom: (Color?) -> Unit) {
    val nav = rememberAppNavState()
    val coordinator = vm.coordinator
    val playerVm: PlayerViewModel = hiltViewModel()
    val waveVm: WaveViewModel = hiltViewModel()
    val wave by waveVm.ui.collectAsStateWithLifecycle()
    val currentTrack by playerVm.currentTrack.collectAsStateWithLifecycle()
    val online by vm.isOnline.collectAsStateWithLifecycle()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val back = LocalBackDispatcher.current
    var playerOpen by remember { mutableStateOf(false) }
    var onboardingLogin by remember { mutableStateOf(false) }
    val searchFocus = remember { com.volna.music.ui.SearchFocusRequest() }
    val settings by vm.settings.collectAsStateWithLifecycle()
    var tourRequested by rememberSaveable { mutableStateOf(false) }
    // запуск в трей окна не создаёт, поэтому знакомство дожидается первого открытия сам по себе
    val showTour = tourRequested || shouldShowTour(settings, deferred = false)
    val tourShown by rememberUpdatedState(showTour)

    val navigator = remember(nav) {
        Navigator(push = nav::push, selectTab = nav::select, back = { nav.back() }, openPlayer = { playerOpen = true })
    }

    LaunchedEffect(coordinator) {
        coordinator.startSync()
        launch { coordinator.navCommands.collect { r -> nav.push(r); playerOpen = false } }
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

    // «Назад»: Esc / Alt+←. Порядок регистрации важен: последний включённый обрабатывает первым.
    androidx.activity.compose.BackHandler(enabled = nav.canGoBack()) { nav.back() }
    androidx.activity.compose.BackHandler(enabled = playerOpen) { playerOpen = false }
    // чистый вид плеера с клипом: панель «Очередь»/«Текст» помнится, пока плеер развёрнут; Esc сначала закрывает её
    val clipSurface = LocalDesktopContainer.current.clips.surface
    val clean = rememberCleanView(clipSurface, playerOpen)
    var panel by remember { mutableStateOf<PlayerPanel?>(null) }
    // вкладка обычного плеера и панель связаны: читавшему «Текст» при появлении клипа открывается он же, а сама по себе
    // «Очередь» поверх клипа не открывается
    var tab by remember { mutableStateOf(PlayerPanel.Queue) }
    var overlayTab by remember { mutableStateOf(PlayerPanel.Queue) }
    if (playerOpen) overlayTab = tab
    LaunchedEffect(playerOpen) { if (!playerOpen) { panel = null; tab = PlayerPanel.Queue } }
    val switchTab: (PlayerPanel) -> Unit = { if (it != tab) { tab = it; panel = it.takeIf { t -> t == PlayerPanel.Lyrics } } }
    androidx.activity.compose.BackHandler(enabled = clean && panel != null) { panel = null }
    val cleanAmount = animateFloatAsState(if (clean) 1f else 0f, tween(CLEAN_FADE_MS), label = "cleanRoot")
    // уезжающий при сворачивании плеер остаётся в том виде, в каком был
    var overlayClean by remember { mutableStateOf(false) }
    if (playerOpen) overlayClean = clean

    val desktopPlayer = LocalServiceRegistry.current.get<com.volna.music.desktop.player.DesktopPlayerController>()
    androidx.compose.runtime.DisposableEffect(nav, playerVm) {
        DesktopShortcuts.handler = handler@{ a ->
            if (tourShown) return@handler // за знакомством ничего не должно играть и переключаться
            when (a) {
                DesktopShortcuts.Action.PlayPause -> playerVm.playPause()
                DesktopShortcuts.Action.Next -> playerVm.next()
                DesktopShortcuts.Action.Previous -> playerVm.previous()
                DesktopShortcuts.Action.VolumeUp -> desktopPlayer.setVolume((desktopPlayer.volume.value + 0.05f).coerceAtMost(1f))
                DesktopShortcuts.Action.VolumeDown -> desktopPlayer.setVolume((desktopPlayer.volume.value - 0.05f).coerceAtLeast(0f))
                DesktopShortcuts.Action.Search -> { playerOpen = false; nav.select(Tab.Search); searchFocus.pending = true }
                DesktopShortcuts.Action.Like -> playerVm.toggleLike()
            }
        }
        onDispose { DesktopShortcuts.handler = null }
    }
    // за знакомством и выбором артистов пробел остаётся обычной клавишей интерфейса
    androidx.compose.runtime.SideEffect { DesktopShortcuts.spaceBlocked = showOnboarding || showTour }

    val palette = rememberCoverPalette(currentTrack?.thumbnailUrl, currentTrack?.title ?: "lyra")
    val auraColors = if (currentTrack == null) BrandAura else listOf(palette.dominant.aura(), palette.vibrant.aura(), BrandAura[2])
    val coverAccent = if (currentTrack == null) null else palette.toAccent()
    val isDark = MaterialTheme.volna.isDark
    // без слоя-источника размытия: на desktop он рисовал сам себя (бесконечная рекурсия Skiko), см. Modifier.glass
    val chromeVisible = !nav.hidesChrome
    val onWave = nav.top == Route.Wave
    val sidebarVisible = chromeVisible || onWave // на «Волне» боковая панель остаётся, нижней панели плеера нет
    val screenColor = MaterialTheme.colorScheme.background // читать до when, см. LyraRoot
    val bareBottom = when {
        showOnboarding || showTour -> screenColor
        chromeVisible -> null
        onWave && !playerOpen -> Color.Black // «Волна» чёрная в любой теме
        else -> screenColor
    }
    androidx.compose.runtime.SideEffect { onBareBottom(bareBottom) }
    // клип на фоне: есть ли сейчас место, где он виден. В светлой теме это только полный плеер (он всегда тёмный)
    val clips = LocalDesktopContainer.current.clips
    val graphics = remember { com.volna.music.desktop.RenderMode.clipBlocker() }
    val clipHidden = com.volna.music.desktop.clip.clipHiddenReason(
        tour = showTour, onboarding = showOnboarding, graphics = graphics, lowPower = LowPower.enabled,
        lowPowerAuto = LowPower.mode == LowPowerMode.AUTO, dark = isDark, playerOpen = playerOpen, top = nav.top,
    )
    LaunchedEffect(clipHidden) { clips.setShown(clipHidden == null, clipHidden.orEmpty()) }
    androidx.compose.runtime.SideEffect { NavProbe.listener?.invoke(nav) }
    androidx.compose.runtime.SideEffect { com.volna.music.desktop.StartupTrace.mark("каркас") }

    CompositionLocalProvider(
        LocalNavigator provides navigator,
        LocalChromeBottomPadding provides 36.dp,
        com.volna.music.ui.LocalDesktopUi provides true,
        com.volna.music.ui.LocalDeviceWords provides com.volna.music.ui.DeviceWords("на этом компьютере", "на компьютере"),
        com.volna.music.ui.LocalSearchFocusRequest provides searchFocus,
        LocalReselectTick provides nav.reselectTick,
        LocalCoverAccent provides coverAccent,
        LocalOpenTour provides { tourRequested = true },
        com.volna.music.ui.components.LocalHoverPrepare provides { id: String -> desktopPlayer.prepare(id) },
        com.volna.music.ui.screens.wave.LocalWaveLogoFit provides true,
        com.volna.music.ui.screens.wave.LocalWaveLevelsOverride provides DebugWave.levels,
    ) {
        Box(
            Modifier.fillMaxSize()
                .drawWithContent { drawContent(); com.volna.music.desktop.StartupTrace.finish("первый кадр") }
                .onPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Press, androidx.compose.ui.input.pointer.PointerEventPass.Initial) { e ->
                    e.changes.firstOrNull()?.position?.let { com.volna.music.ui.components.DesktopPointer.x = it.x.toInt(); com.volna.music.ui.components.DesktopPointer.y = it.y.toInt() }
                    if (e.buttons.isBackPressed) back.dispatch()
                }
                .onPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Move, androidx.compose.ui.input.pointer.PointerEventPass.Initial) { e ->
                    e.changes.firstOrNull()?.position?.let { com.volna.music.ui.components.DesktopPointer.x = it.x.toInt(); com.volna.music.ui.components.DesktopPointer.y = it.y.toInt() }
                },
        ) {
            Box(Modifier.fillMaxSize()) {
                if (isDark) {
                    // под клипом и под раскрытым плеером (у него свой снег) снег не нужен
                    AuraBackground(auraColors, Modifier.fillMaxSize(), snow = !playerOpen && !clips.surface.visible)
                    ClipBackdrop(clips.surface, ClipShadeMain, Modifier.fillMaxSize(), clean = { cleanAmount.value })
                }
                if (!isDark && !playerOpen) com.volna.music.ui.season.SeasonSnow()
                run {
                    Column(Modifier.fillMaxSize()) {
                        Row(Modifier.weight(1f).fillMaxWidth()) {
                            if (sidebarVisible) Sidebar(
                                tab = nav.tab, top = nav.top, waveActive = wave.active,
                                onTab = { t -> playerOpen = false; nav.select(t) },
                                onWave = { playerOpen = false; if (!wave.active) waveVm.playPause(); nav.push(Route.Wave) },
                                onStats = { playerOpen = false; if (nav.tab != Tab.Profile) nav.select(Tab.Profile); nav.push(Route.Stats) },
                                onLogin = { playerOpen = false; nav.push(Route.Login) },
                            )
                            Box(Modifier.weight(1f).fillMaxSize()) {
                                BoxWithConstraints(Modifier.fillMaxSize().then(if (onWave) Modifier else Modifier.bottomFade(28.dp))) {
                                    val cardW = when { maxWidth < 900.dp -> 164.dp; maxWidth < 1300.dp -> 184.dp; maxWidth < 1700.dp -> 208.dp; else -> 232.dp }
                                    CompositionLocalProvider(
                                        com.volna.music.ui.LocalWideRows provides (maxWidth >= 760.dp),
                                        com.volna.music.ui.LocalCardWidth provides cardW,
                                    ) { NavContent(nav) }
                                }
                                PlayerOverlay(playerOpen) {
                                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                                        DesktopFullPlayer(
                                            onCollapse = { playerOpen = false }, vm = playerVm,
                                            clean = if (playerOpen) clean else overlayClean, panel = panel, onClosePanel = { panel = null },
                                            tab = if (playerOpen) tab else overlayTab, onTab = switchTab,
                                        )
                                    }
                                }
                            }
                        }
                        if (chromeVisible) {
                            if (!online) OfflineBanner()
                            PlayerBar(
                                playerVm, playerOpen, onTogglePlayer = { playerOpen = !playerOpen },
                                clean = clean, selected = if (!playerOpen) null else if (clean) panel else tab,
                                onPanel = {
                                    when {
                                        // из свёрнутого плеер открывается сразу с текстом
                                        !playerOpen -> { playerOpen = true; tab = it; panel = it }
                                        // поверх клипа панель открывается и закрывается
                                        clean -> if (panel == it) panel = null else { panel = it; tab = it }
                                        // без клипа это вкладка справа; повторное нажатие возвращает «Очередь»
                                        else -> switchTab(if (tab == it) PlayerPanel.Queue else it)
                                    }
                                },
                            )
                        }
                    }
                }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 104.dp, start = 8.dp, end = 8.dp)) { data ->
                Snackbar(
                    data, shape = MaterialTheme.shapes.medium,
                    containerColor = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                    actionColor = MaterialTheme.colorScheme.inversePrimary,
                )
            }
            // выбор артистов — после знакомства
            if (showOnboarding && !showTour) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    if (onboardingLogin) {
                        LoginScreen(onDone = { onboardingLogin = false }, modifier = Modifier.fillMaxSize())
                        androidx.activity.compose.BackHandler { onboardingLogin = false }
                    } else {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            BoxWithConstraints(Modifier.widthIn(max = 1040.dp)) {
                                CompositionLocalProvider(com.volna.music.ui.LocalWideRows provides (maxWidth >= 760.dp)) { OnboardingScreen(onFinished = {}, onLogin = { onboardingLogin = true }) }
                            }
                        }
                    }
                }
            }
        }
        TrackMenuHost()
        ArtistPickerHost(coordinator)
        // последним: поверх всего, и его «назад» главнее остальных
        if (showTour) TourScreen(fromSettings = tourRequested, onClose = { vm.finishTour(); tourRequested = false })
        com.volna.music.ui.season.LaunchPrompts(busy = showTour || showOnboarding || playerOpen || nav.top == Route.Wave || nav.top == Route.Login)
    }
}

@Composable
private fun OfflineBanner() {
    androidx.compose.material3.Text(
        "Нет связи с интернетом. Lyra попробует снова автоматически.",
        modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.errorContainer).padding(horizontal = 16.dp, vertical = 6.dp),
        color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.labelLarge,
    )
}

@Composable
private fun NavContent(nav: AppNavState, modifier: Modifier = Modifier) {
    val holder = rememberSaveableStateHolder()
    val key = ScreenKey(nav.tab, nav.depth, nav.top)
    val stores = remember { ScreenStores() }
    // ViewModel экрана (artist:<id> и т.п.) очищаются, когда экран ушёл из стека; пауза даёт доиграть анимацию ухода
    LaunchedEffect(nav) {
        snapshotFlow { Tab.entries.flatMap { t -> nav.stack(t).mapIndexed { i, r -> ScreenKey(t, i + 1, r).id } }.toSet() }
            .collect { alive ->
                val stale = stores.retain(alive).filter { it.split("/").getOrNull(2) != "root" }
                if (stale.isNotEmpty()) launch {
                    kotlinx.coroutines.delay(800)
                    val nowAlive = Tab.entries.flatMap { t -> nav.stack(t).mapIndexed { i, r -> ScreenKey(t, i + 1, r).id } }.toSet() + key.id
                    stale.filter { it !in nowAlive }.forEach { stores.clear(it) }
                }
            }
    }
    AnimatedContent(
        targetState = key, modifier = modifier,
        transitionSpec = {
            val spec: ContentTransform = if (initialState.tab != targetState.tab || initialState.depth != targetState.depth)
                fadeIn(tween(Motion.Medium, delayMillis = 60, easing = Motion.Emphasized)) togetherWith fadeOut(tween(Motion.Fast))
            else EnterTransition.None togetherWith ExitTransition.None
            spec.apply { targetContentZIndex = if (targetState.depth >= initialState.depth) 1f else 0f }
        },
        label = "nav",
    ) { k ->
        holder.SaveableStateProvider(k.id) {
            Box(Modifier.fillMaxSize()) {
                CompositionLocalProvider(androidx.hilt.lifecycle.viewmodel.compose.LocalScreenViewModelStoreOwner provides (if (k.route != null) stores.ownerFor(k.id) else null)) { Screen(k, nav) }
            }
        }
    }
}

@Composable
private fun Screen(k: ScreenKey, nav: AppNavState) {
    when (val r = k.route) {
        null -> when (k.tab) {
            Tab.Home -> HomeScreen()
            Tab.Search -> SearchScreen()
            Tab.Collection -> CollectionScreen() // ширину колонок/сетки выбирает сам экран (LocalDesktopUi)
            Tab.Profile -> DesktopSettingsScreen()
        }
        is Route.Artist -> ArtistScreen(r.id)
        is Route.ArtistTracks -> ArtistTracksScreen(r.id)
        is Route.Album -> AlbumScreen(r.id)
        is Route.Playlist -> PlaylistScreen(r.id)
        is Route.Browse -> BrowseScreen(r.browseId, r.params, r.title)
        Route.Liked -> LikedScreen()
        Route.Stats -> Capped(1100) { com.volna.music.ui.screens.stats.StatsScreen() }
        Route.Wave -> com.volna.music.ui.screens.wave.WaveScreen()
        Route.Login -> LoginScreen(onDone = { nav.back() }, modifier = Modifier.fillMaxSize())
        Route.Diagnostics -> LogScreen(onBack = { nav.back() })
        Route.Storage, Route.StorageDownloads -> Box(Modifier.fillMaxSize()) // на desktop нет загрузок
    }
}

/** Полноэкранный плеер поверх содержимого (вынесено из Row/Box, чтобы не путать неявные receiver-ы AnimatedVisibility). */
@Composable
private fun PlayerOverlay(visible: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(
        visible = visible, modifier = Modifier.fillMaxSize(),
        enter = slideInVertically(tween(Motion.Medium, easing = Motion.Emphasized)) { it / 3 } + fadeIn(tween(Motion.Short)),
        exit = slideOutVertically(tween(Motion.Short, easing = Motion.Emphasized)) { it / 3 } + fadeOut(tween(Motion.Fast)),
    ) { content() }
}

/** Только для проверочных кадров: `-Dlyra.wavePeak=1` держит бас на максимуме. */
private object DebugWave {
    val levels: com.volna.music.domain.Bands? =
        if (System.getProperty("lyra.wavePeak") == "1") com.volna.music.domain.Bands(1f, 0.6f, 0.8f) else null
}

/** Плавное затухание содержимого у нижнего края (под панелью плеера), чтобы заголовки не «обрезались» резкой линией. */
private fun Modifier.bottomFade(height: androidx.compose.ui.unit.Dp): Modifier =
    this.graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val h = height.toPx()
            drawRect(
                androidx.compose.ui.graphics.Brush.verticalGradient(
                    0f to androidx.compose.ui.graphics.Color.Black, ((size.height - h) / size.height).coerceIn(0f, 1f) to androidx.compose.ui.graphics.Color.Black,
                    1f to androidx.compose.ui.graphics.Color.Transparent,
                ),
                blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
            )
        }

/** Экраны-списки (статистика, коллекция) не растягиваются на весь широкий монитор: колонка по центру. */
@Composable
private fun Capped(maxWidthDp: Int, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.widthIn(max = maxWidthDp.dp).fillMaxSize()) { content() }
    }
}
