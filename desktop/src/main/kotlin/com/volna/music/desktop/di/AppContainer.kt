package com.volna.music.desktop.di

import android.content.Context
import android.content.Intent
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.volna.music.data.auth.AesGcmBox
import com.volna.music.data.auth.AuthRepositoryImpl
import com.volna.music.data.auth.SecretBox
import com.volna.music.data.auth.SessionStore
import com.volna.music.data.innertube.InnertubeConfig
import com.volna.music.data.innertube.InnertubeMusicRepository
import com.volna.music.data.settings.SearchHistoryStore
import com.volna.music.data.settings.SearchHistoryStoreImpl
import com.volna.music.data.settings.SettingsRepositoryImpl
import com.volna.music.data.likes.LikeStateStore
import com.volna.music.data.stats.FileStatsDao
import com.volna.music.data.stats.ListenSink
import com.volna.music.data.stats.StatsDao
import com.volna.music.data.stats.StatsRecorder
import com.volna.music.data.stats.StatsRepository
import com.volna.music.data.stats.GenreCache
import com.volna.music.data.stats.GenreService
import com.volna.music.data.stats.ItunesGenres
import com.volna.music.data.stats.toRecord
import com.volna.music.data.stats.TrackTagsProvider
import com.volna.music.data.stats.WaveTrackTags
import com.volna.music.data.stream.ClientHealth
import com.volna.music.data.stream.AlternativeStore
import com.volna.music.data.stream.MusicAlternativeFinder
import com.volna.music.data.stream.NewPipeJsPlayer
import com.volna.music.data.stream.NewPipeSource
import com.volna.music.data.stream.NoPoTokenProvider
import com.volna.music.data.stream.PlaybackReporterImpl
import com.volna.music.data.stream.PlayerApi
import com.volna.music.data.stream.PoTokenProvider
import com.volna.music.data.stream.RangeProbe
import com.volna.music.data.stream.StreamResolverExtras
import com.volna.music.data.stream.StreamResolverImpl
import com.volna.music.data.stream.JsPlayer
import com.volna.music.desktop.AppPaths
import com.volna.music.desktop.audio.AudioEngine
import com.volna.music.desktop.audio.createAudioEngine
import com.volna.music.desktop.data.DesktopNetworkMonitor
import com.volna.music.desktop.data.CachingMusicRepository
import com.volna.music.desktop.data.FileWaveStore
import com.volna.music.desktop.data.LibraryCache
import com.volna.music.desktop.data.NoDownloads
import com.volna.music.desktop.data.SafeFiles
import com.volna.music.desktop.log.AppLog
import com.volna.music.desktop.data.SessionKeeper
import com.volna.music.desktop.platform.Autostart
import com.volna.music.desktop.platform.createAutostart
import com.volna.music.desktop.platform.BrowserSession
import com.volna.music.desktop.platform.GoogleLogin
import com.volna.music.desktop.platform.MediaControls
import com.volna.music.desktop.platform.SecretStore
import com.volna.music.desktop.platform.createBrowserSession
import com.volna.music.desktop.platform.createMediaControls
import com.volna.music.desktop.platform.createSecretStore
import com.volna.music.desktop.player.DesktopPlayerController
import com.volna.music.desktop.player.EngineAudioLevels
import com.volna.music.desktop.player.MediaControlsBridge
import com.volna.music.di.AppScope
import com.volna.music.domain.AudioLevels
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.DownloadRepository
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.NetworkMonitor
import com.volna.music.domain.PlaybackEventBus
import com.volna.music.domain.PlaybackEventBusImpl
import com.volna.music.domain.PlaybackReporter
import com.volna.music.domain.PlayerController
import com.volna.music.domain.SettingsRepository
import com.volna.music.domain.StreamResolver
import com.volna.music.domain.ThemeMode
import com.volna.music.domain.WaveEngine
import com.volna.music.player.QueueSnapshotStore
import com.volna.music.player.SleepTimer
import com.volna.music.wave.WaveConfig
import com.volna.music.wave.WaveEngineImpl
import com.volna.music.wave.store.WaveStore
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Сборка графа зависимостей desktop-приложения (вместо Hilt-модулей Android-версии). Привязки повторяют
 * `*Module.kt` из app/src/main/java; остальное создаётся по `@Inject`-конструкторам через [ServiceRegistry].
 */
class AppContainer(
    val log: (String) -> Unit = AppLog.logger,
    val secrets: SecretStore = createSecretStore(AppPaths.dataDir, AppLog.logger),
    browserSession: BrowserSession = createBrowserSession(AppPaths.dataDir, AppLog.logger),
    val audio: AudioEngine = createAudioEngine(AppLog.logger),
    val mediaControls: MediaControls = createMediaControls(AppLog.logger),
    val autostart: Autostart = createAutostart(),
) : AutoCloseable {
    val appScope: CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> AppLog.e("AppScope", "Необработанное исключение в корутине", e) },
    )
    /** Scope файла настроек: пока он не завершён, DataStore держит файл и второй контейнер в той же JVM его не откроет. */
    private val prefsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val googleLogin: GoogleLogin = browserSession.login
    /** Держит вход живым: время от времени скрыто открывает профиль браузера, в котором выполнен вход. */
    val sessionKeeper = SessionKeeper(browserSession.kept, appScope, log)
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
    val json: Json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true; isLenient = true }
    val context = Context(AppPaths.filesDir).apply { intentHandler = DesktopIntents }

    private fun innerTubeClient() = http.newBuilder().callTimeout(15, TimeUnit.SECONDS).build()

    val registry = ServiceRegistry().apply {
        bind<OkHttpClient> { http }
        bind<Json> { json }
        bind<CoroutineScope> { appScope }
        bind<Context> { context }
        bind<PlaybackEventBus> { get<PlaybackEventBusImpl>() }

        // вход: сессия хранится зашифрованной (ключ — под защитой SecretStore/DPAPI)
        bind<AuthRepositoryImpl> {
            val repo = AuthRepositoryImpl(
                context, http, json, SessionStore(File(AppPaths.filesDir, "volna_session.bin"), SecretStoreBox(secrets), json),
                browser = sessionKeeper,
                onAccountDropped = { get<LibraryCache>().clear() },
            )
            sessionKeeper.attach(SessionKeeper.Target(repo::applyBrowserCookies, repo::hasKeptSession, repo::hasSavedSession, { repo.sessionExpired.value }))
            repo
        }
        bind<AuthRepository> { get<AuthRepositoryImpl>() }

        bind<InnertubeConfig> { InnertubeConfig() }
        // главная, плейлисты и лайки запоминаются на диске и при запуске показываются сразу
        bind<LibraryCache> { LibraryCache(File(AppPaths.filesDir, "cache"), log) }
        bind<MusicRepository> { CachingMusicRepository(get<InnertubeMusicRepository>().also { it.rejectGuestHome = true }, get(), get()) }

        // воспроизведение: цепочка клиентов InnerTube → NewPipe
        bind<PoTokenProvider> { NoPoTokenProvider }
        bind<JsPlayer> { NewPipeJsPlayer(http) }
        bind<PlayerApi> { PlayerApi(innerTubeClient(), json, get(), get(), get()) }
        bind<ClientHealth> {
            val prefs = context.getSharedPreferences("volna_stream_health", Context.MODE_PRIVATE)
            ClientHealth(object : ClientHealth.Persistence {
                override fun load(): String? = prefs.getString("stats", null)
                override fun save(text: String) { prefs.edit().putString("stats", text).apply() }
            })
        }
        bind<StreamResolverImpl> {
            val music = get<MusicRepository>()
            StreamResolverImpl(
                get<PlayerApi>(), RangeProbe(innerTubeClient()), NewPipeSource(innerTubeClient()), get<AuthRepository>(), get<ClientHealth>(),
                get<PoTokenProvider>(), get<JsPlayer>(), MusicAlternativeFinder { music }, alternativeStore(), appScope,
            )
        }
        bind<StreamResolver> { get<StreamResolverImpl>() }
        bind<com.volna.music.domain.ClipResolver> {
            com.volna.music.data.stream.createClipResolver(
                innerTubeClient(), json, get<AuthRepository>(), get<InnertubeConfig>(),
                get<PlayerApi>(), get<JsPlayer>(), get<StreamResolverImpl>(),
                com.volna.music.desktop.clip.FfmpegPcmDecoder(),
            )
        }
        bind<StreamResolverExtras> { get<StreamResolverImpl>() }
        bind<PlaybackReporter> { PlaybackReporterImpl(innerTubeClient(), get<PlayerApi>(), get<AuthRepository>()) }

        // настройки
        bind<DataStore<Preferences>> {
            val prefsFile = File(AppPaths.filesDir, "volna_ui.preferences_pb")
            PreferenceDataStoreFactory.create(
                // повреждённый файл настроек откладывается в сторону (с записью в журнал), запуск идёт с настройками по умолчанию
                corruptionHandler = ReplaceFileCorruptionHandler { e -> SafeFiles.quarantine(prefsFile, log, e); emptyPreferences() },
                scope = prefsScope,
            ) { prefsFile }
        }
        bind<SettingsRepository> { SettingsRepositoryImpl(get(), appScope) }
        bind<SearchHistoryStore> { SearchHistoryStoreImpl(get()) }

        bind<NetworkMonitor> { DesktopNetworkMonitor(appScope) }
        bind<DownloadRepository> { NoDownloads() }

        // «Волна»: профиль вкуса хранится в файле wave/profile.json (атомарная запись)
        bind<WaveConfig> { WaveConfig() }
        bind<FileWaveStore> { FileWaveStore(File(AppPaths.filesDir, "wave/profile.json"), log) }
        bind<WaveStore> { get<FileWaveStore>() }
        bind<WaveEngine> { get<WaveEngineImpl>() }

        // статистика
        bind<FileStatsDao> { FileStatsDao(File(AppPaths.filesDir, "stats.json"), log) }
        bind<StatsDao> { get<FileStatsDao>() }
        bind<TrackTagsProvider> { get<WaveTrackTags>() }
        bind<ListenSink> { get<StatsRecorder>() }
        bind<GenreService> {
            val dao = get<StatsDao>()
            GenreService(
                { dao.allListens().map { it.toRecord() } }, dao.observeCount(), get(), get(),
                ItunesGenres(http, json), GenreCache(File(AppPaths.filesDir, "artist_genres.json")), appScope,
            )
        }
        bind<StatsRepository> { StatsRepository(get(), get(), AppPaths.exportsDir, get()) }

        // плеер
        bind<AudioEngine> { audio }
        bind<SleepTimer> { SleepTimer(appScope) }
        bind<DesktopPlayerController> {
            DesktopPlayerController(
                engine = audio, resolver = get(), settings = get(), bus = get(), waveEngine = get(), network = get(),
                reporter = get(), listens = get(), likeResolver = get(), http = http, sleepTimer = get(),
                snapshots = queueStore(),
                appScope = appScope, log = log,
                lookupTrack = { id -> get<MusicRepository>().track(id) },
                likes = get(), onVolumeChanged = { v -> DesktopPrefs(context).volumePercent = Math.round(v * 100) },
                songs = get<com.volna.music.domain.ClipSongs>()::songFor,
            )
        }
        bind<PlayerController> { get<DesktopPlayerController>() }
        bind<AudioLevels> { EngineAudioLevels(audio, appScope) }
    }

    private fun queueStore(): QueueSnapshotStore {
        val file = File(AppPaths.filesDir, "player/queue.json").also { it.parentFile.mkdirs() }
        // повреждённый снимок очереди откладываем в сторону заранее: загрузчик Android-кода молча вернул бы пусто и затёр его
        SafeFiles.readParsed(file, log) { json.decodeFromString(com.volna.music.player.QueueSnapshot.serializer(), it) }
        return QueueSnapshotStore(file, json)
    }

    private fun alternativeStore(): AlternativeStore {
        val prefs = context.getSharedPreferences("volna_stream_alt", Context.MODE_PRIVATE)
        val timePrefix = "t:"
        return object : AlternativeStore {
            override fun load(): Map<String, String> = prefs.all.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }.toMap()
            override fun save(map: Map<String, String>) {
                val times = prefs.all.filterKeys { it.startsWith(timePrefix) }
                prefs.edit().apply { clear(); times.forEach { (k, v) -> (v as? Long)?.let { putLong(k, it) } }; map.forEach { (k, v) -> putString(k, v) } }.apply()
            }
            override fun loadTimes(): Map<String, Long> =
                prefs.all.mapNotNull { (k, v) -> if (k.startsWith(timePrefix) && v is Long) k.removePrefix(timePrefix) to v else null }.toMap()
            override fun saveTimes(times: Map<String, Long>) {
                prefs.edit().apply { prefs.all.keys.filter { it.startsWith(timePrefix) }.forEach(::remove); times.forEach { (k, v) -> putLong(timePrefix + k, v) } }.apply()
            }
        }
    }

    val player: DesktopPlayerController get() = registry.get()

    /** HWND окна (0, пока его нет): по нему видно, не закрыто ли окно другим. */
    @Volatile var windowHandle = 0L
    private val screenState = lazy { com.volna.music.desktop.platform.createScreenState(log) }

    /** Клип на фоне: один декодер на основное окно и полный плеер. Создаётся при первом обращении (окном). */
    private val clipsLazy = lazy {
        com.volna.music.desktop.clip.ClipController(
            scope = appScope, resolver = { registry.get<com.volna.music.domain.ClipResolver>() }, client = http,
            playback = player.state, audio = { audio.state.value }, log = log, enabled = DesktopPrefs(context).clipBackground,
            outside = com.volna.music.desktop.clip.ClipSurroundings(screenState.value, { windowHandle })::reason,
        )
    }
    val clips: com.volna.music.desktop.clip.ClipController by clipsLazy
    /** Локальное управление из мода Minecraft; включается в Main по настройке. */
    val remote = com.volna.music.desktop.remote.MinecraftRemote(AppPaths.dataDir, { show -> remoteDeps(show) }, log)

    private fun remoteDeps(show: () -> Boolean) = com.volna.music.desktop.remote.RemoteDeps(
        player = player, music = registry.get(), settings = settings, auth = registry.get(), network = registry.get(),
        likes = registry.get<LikeStateStore>().statuses,
        rate = { track, status -> registry.get<com.volna.music.ui.navigation.UiCoordinator>().rate(track, status) },
        show = show, appVersion = com.volna.music.BuildConfig.VERSION_NAME, log = log,
    )
    private var mediaBridge: MediaControlsBridge? = null
    val auth: AuthRepositoryImpl get() = registry.get()
    val settings: SettingsRepository get() = registry.get()

    /** Первый запуск: тема «Чёрная», как в Android. Выполняется один раз. */
    fun applyFirstRunDefaults() {
        // системная панель мультимедиа и медиа-клавиши
        if (mediaBridge == null) mediaBridge = MediaControlsBridge(mediaControls, player)
        // потеря входа и повторный вход (на Android это делает AppSession)
        registry.get<com.volna.music.ui.navigation.AccountWatcher>().start()
        auth // создать репозиторий: он подключается к удержанию входа
        sessionKeeper.start(registry.get<NetworkMonitor>().isOnline)
        appScope.launch {
            // сохранённого входа нет вовсе — прежнему кэшу не место на диске
            if (!auth.hasSavedSession()) registry.get<LibraryCache>().clear()
        }
        appScope.launch {
            // связь вернулась: запросы, не прошедшие без неё, повторяются (на экранах пока прошлые списки)
            registry.get<NetworkMonitor>().isOnline.drop(1).collect { if (it) registry.get<com.volna.music.ui.navigation.UiCoordinator>().requestRefresh() }
        }
        val prefs = DesktopPrefs(context)
        audio.setNormalization(prefs.normalize)
        prefs.output?.let { runCatching { audio.selectOutput(it) } }
        player.setVolume(prefs.volumePercent / 100f)
        // жанры артистов: сама ждёт и согласия, и пока пройдёт запуск
        registry.get<GenreService>().start()
        appScope.launch {
            val s = settings
            s.loaded.first { it }
            val prefs = context.getSharedPreferences("lyra_desktop", Context.MODE_PRIVATE)
            if (!prefs.getBoolean("defaults_applied", false)) {
                s.update { it.copy(theme = ThemeMode.BLACK) }
                prefs.edit().putBoolean("defaults_applied", true).apply()
            }
        }
    }

    /** Текст «Скопировать отчёт о волне» (экран диагностики на desktop исключён): источники, пул, доли слотов, последние 30 выданных треков. */
    fun waveReportText(): String {
        val w = registry.get<com.volna.music.wave.WaveDiagnostics>().snapshot.value
        return if (w.refillCount == 0 && w.served.isEmpty()) "Волна ещё не запускалась" else w.reportText()
    }

    /**
     * Завершение за ~3 с: сначала данные (очередь, статистика, волна, настройки), потом остановка звука и медиа-панели.
     * Всё выполняется в отдельном потоке-демоне; что не успело — бросается, процесс завершает вызывающий (exitProcess).
     */
    override fun close() {
        val worker = Thread({
            fun step(name: String, block: () -> Unit) {
                val t = System.nanoTime()
                runCatching { block() }.onFailure { AppLog.w("Lyra", "завершение: шаг «$name» не удался: ${it.javaClass.simpleName}") }
                val ms = (System.nanoTime() - t) / 1_000_000
                if (ms > 300) AppLog.i("Lyra", "завершение: «$name» занял $ms мс")
            }
            // первым: скрытый браузер должен успеть закрыться до выхода процесса
            step("скрытый браузер") { sessionKeeper.close(1_200) }
            step("управление из Minecraft") { remote.close() }
            step("мост медиа-клавиш") { mediaBridge?.close() }
            step("клип на фоне") { if (clipsLazy.isInitialized()) clips.close() }
            step("наблюдение за экраном") { if (screenState.isInitialized()) screenState.value.close() }
            step("плеер и очередь") { player.close() }
            step("статистика") { kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeoutOrNull(1_000) { registry.get<com.volna.music.data.stats.StatsRecorder>().flush() } } }
            step("файл статистики") { registry.get<FileStatsDao>().close() }
            step("профиль волны") { registry.get<FileWaveStore>().close() }
            step("настройки") { DesktopPrefs.flushAll() }
            step("звук") { audio.close() }
            step("медиа-панель") { mediaControls.close() }
            appScope.cancel()
            // последним: начатая запись настроек успевает, а файл освобождается до возврата из close()
            step("файл настроек") { kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeoutOrNull(500) { prefsScope.coroutineContext.job.cancelAndJoin() } } }
        }, "lyra-shutdown").apply { isDaemon = true; start() }
        worker.join(CLOSE_BUDGET_MS)
        if (worker.isAlive) AppLog.w("Lyra", "завершение не уложилось в ${CLOSE_BUDGET_MS} мс, выхожу принудительно")
    }

    private companion object { const val CLOSE_BUDGET_MS = 3_000L }
}

/** SecretBox для файла сессии: AES-GCM, ключ (32 случайных байта) хранится в [SecretStore] (на Windows — DPAPI текущего пользователя). */
class SecretStoreBox(private val store: SecretStore, private val name: String = "session-key") : SecretBox {
    private val delegate: SecretBox by lazy {
        val key = store.load(name)?.takeIf { it.size == 32 } ?: ByteArray(32).also { java.security.SecureRandom().nextBytes(it); store.save(name, it) }
        AesGcmBox { javax.crypto.spec.SecretKeySpec(key, "AES") }
    }
    override fun encrypt(plain: ByteArray) = delegate.encrypt(plain)
    override fun decrypt(blob: ByteArray) = delegate.decrypt(blob)
}

/** Куда ведёт «startActivity» из общего кода: ссылки — в браузер, файлы — в Проводник, «Поделиться» — в буфер обмена. */
object DesktopIntents : android.content.IntentHandler {
    override fun handle(intent: Intent) {
        val data = intent.dataString
        when {
            intent.action == Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
                runCatching { java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(text), null) }
            }
            data != null && File(data).exists() -> runCatching {
                if (System.getProperty("os.name").lowercase().contains("win")) ProcessBuilder("explorer.exe", "/select,", data).start()
                else java.awt.Desktop.getDesktop().open(File(data).parentFile)
            }
            data != null && data.startsWith("ms-settings:") -> runCatching { ProcessBuilder("cmd", "/c", "start", "", data).start() }
            data != null && (data.startsWith("https://") || data.startsWith("http://")) -> runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI(data)) }
        }
    }
}
