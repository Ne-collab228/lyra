package com.volna.music.domain

import com.volna.music.domain.model.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import java.io.File

/*
 * Контракты между модулями. Каждый интерфейс реализует ровно один модуль
 * (владелец указан в KDoc и в docs/ARCHITECTURE.md). Менять сигнатуры — только через координатора.
 */

// ───────────── Вход (владелец: модуль auth/stream) ─────────────

sealed interface AuthState {
    data object Guest : AuthState
    data class LoggedIn(val account: Account) : AuthState
}

private val NEVER_EXPIRED: StateFlow<Boolean> = kotlinx.coroutines.flow.MutableStateFlow(false)
private val ALWAYS_LOADED: StateFlow<Boolean> = kotlinx.coroutines.flow.MutableStateFlow(true)

interface AuthRepository {
    val state: StateFlow<AuthState>

    /** true, если сессия Google протухла (401/403 или loggedOut): состояние при этом — Guest, UI предлагает войти заново. */
    val sessionExpired: StateFlow<Boolean> get() = NEVER_EXPIRED

    /**
     * Когда о потере входа пора сказать сообщением: сервер подтвердил отказ. [sessionExpired] может стать true
     * и без этого (вход из файла, а проверить его нечем) — тогда только состояние на экранах.
     */
    val sessionExpiredNotice: StateFlow<Boolean> get() = sessionExpired

    /** true, пока при запуске сохранённый вход проверяется и восстанавливается: это ещё не «гость». */
    val sessionChecking: StateFlow<Boolean> get() = NEVER_EXPIRED

    /** Дождаться восстановления сохранённой сессии (читается асинхронно при старте). */
    suspend fun awaitRestored() {}

    /** Перед запросом с cookie: дождаться их обновления, если они заведомо просрочены (Windows). */
    suspend fun awaitFreshCookies() {}

    /** Cookie обновились после того, как запросы уже ушли с просроченными: данные аккаунта стоит перечитать. */
    val cookiesRecovered: Flow<Unit> get() = kotlinx.coroutines.flow.emptyFlow()

    /** Сообщить, что авторизованный запрос показал: сессия больше недействительна. */
    fun reportSessionExpired() {}

    /** Растёт, когда cookie сессии заменены свежими из браузера (Windows). Запрос со старыми можно повторить. */
    val browserRevision: Long get() = 0

    /** Идентичность текущей сессии (null — гость); не меняется при ротации cookie, меняется при входе/выходе/смене аккаунта. */
    val sessionKey: String? get() = null

    /**
     * Смена «личности» завершена: вход (в том числе поверх прежнего), выход, потеря входа, смена аккаунта.
     * null — гость. [state] при повторном входе в тот же аккаунт не меняется, поэтому всё, что запоминает
     * данные аккаунта, следит за этим потоком. Текущее значение приходит сразу при подписке.
     */
    val sessionChanges: Flow<String?>
        get() = state.map { s -> (s as? AuthState.LoggedIn)?.account?.let { sessionKey ?: "${it.email}|${it.pageId}|${it.name}" } }

    /**
     * Запрос, отправленный с сессией [sentKey], получил 401/403/loggedOut: подтвердить (повторной проверкой)
     * и только тогда считать сессию протухшей. Если сессия с тех пор сменилась — игнорировать.
     */
    suspend fun verifyAndReportExpired(sentKey: String?) { reportSessionExpired() }

    /** Обновить cookie сессии из Set-Cookie ответов music.youtube.com (значения не логируются). */
    suspend fun updateCookies(setCookieHeaders: List<String>, sentKey: String? = null) {}

    /** Вызывается экраном входа, когда WebView получил cookie music.youtube.com. */
    suspend fun completeLogin(cookies: String)
    suspend fun logout()

    /** Основной и бренд-аккаунты текущего входа. */
    suspend fun availableAccounts(): List<Account>
    suspend fun selectAccount(account: Account)

    /**
     * Заголовки для запросов InnerTube к [origin]: Cookie, Authorization (SAPISIDHASH),
     * X-Goog-AuthUser, X-Goog-PageId, X-Goog-Visitor-Id, Origin. Для гостя — только visitor-заголовки.
     */
    suspend fun authHeaders(origin: String = "https://music.youtube.com"): Map<String, String>

    /** visitorData (получается и кэшируется автоматически, в т.ч. для гостя). */
    suspend fun visitorData(): String
}

// ───────────── Метаданные YouTube Music (владелец: модуль innertube) ─────────────

interface MusicRepository {
    suspend fun home(continuation: String? = null): Page<Section>
    suspend fun search(query: String, filter: SearchFilter = SearchFilter.ALL, continuation: String? = null): SearchResults
    suspend fun searchSuggestions(query: String): List<String>

    suspend fun artist(id: String): Artist
    suspend fun album(id: String): Album
    /**
     * Тот же альбом, где вместо строк-клипов стоят песни из его плейлиста. Без клипов запросов нет;
     * сбой запроса оставляет альбом как был.
     */
    suspend fun withSongs(album: Album): Album = album
    /** Песня вместо клипа из уже открытого выпуска; запрос только тогда, когда он нужен. Нет пары — тот же трек. */
    suspend fun songFor(track: Track): Track = track
    suspend fun playlist(id: String, continuation: String? = null): Playlist
    /** Страница «Ещё» у полки. */
    suspend fun browse(endpoint: BrowseEndpoint): List<Section>
    /** Страница «Ещё» постранично: без [continuation] первая страница, с ним следующая. */
    suspend fun browsePage(endpoint: BrowseEndpoint, continuation: String? = null): Page<Section> =
        Page(if (continuation == null) browse(endpoint) else emptyList())

    /** Все выпуски артиста (альбомы, синглы, EP), новые первыми. Пустой ответ: отдельной страницы выпусков нет. */
    suspend fun artistReleases(artistId: String, continuation: String? = null): Page<AlbumSummary> = Page(emptyList())

    /** Радио: next с playlistId (RDAMVM<videoId>, радио артиста и т.п.). Основа кандидатов «Моей волны». */
    suspend fun radio(videoId: String? = null, playlistId: String? = null, continuation: String? = null): Page<Track>
    /** Вкладка «Похожее» у трека. */
    suspend fun related(videoId: String): List<Section>
    /**
     * Текст песни: может прийти дважды — сначала обычный, потом с таймингами. null — текста нет.
     * Исключение после первого значения означает, что тайминги сейчас узнать не удалось (стоит повторить позже).
     */
    fun lyrics(track: Track): Flow<Lyrics?>
    /** Метаданные одного трека/видео (по ссылке или id). */
    suspend fun track(videoId: String): Track

    suspend fun moodsAndGenres(): List<MoodCategory>
    suspend fun newReleases(): List<Section>
    suspend fun charts(): List<Section>

    // Библиотека — требуют входа; гостю бросают NotLoggedInException.
    suspend fun likedSongs(continuation: String? = null): Page<Track>
    suspend fun history(): List<Section>
    suspend fun libraryPlaylists(): List<PlaylistSummary>
    suspend fun libraryAlbums(): List<AlbumSummary>
    suspend fun libraryArtists(): List<ArtistSummary>
    suspend fun rate(videoId: String, status: LikeStatus)

    /** Лайк-статус трека для текущего аккаунта (ответ `next`); null — неизвестен или гость. */
    suspend fun likeStatusOf(videoId: String): LikeStatus? = null
    suspend fun createPlaylist(title: String): String
    suspend fun addToPlaylist(playlistId: String, videoIds: List<String>)
    suspend fun removeFromPlaylist(playlistId: String, track: Track)

    /** Подписка на артиста (subscription/subscribe | unsubscribe). Требует входа. */
    suspend fun subscribeArtist(artistId: String, subscribe: Boolean) {
        throw UnsupportedOperationException("subscribeArtist не поддерживается")
    }

    /** Лайк альбома/плейлиста: like/like с target.playlistId (LIKE — добавить в библиотеку, NONE — убрать). Требует входа. */
    suspend fun rateAlbumOrPlaylist(playlistId: String, status: LikeStatus) {
        throw UnsupportedOperationException("rateAlbumOrPlaylist не поддерживается")
    }
}

class NotLoggedInException : Exception("Требуется вход в аккаунт")

/**
 * Последнее известное с диска: экраны показывают это, пока идёт запрос в сеть. Реализуется вместе с
 * [MusicRepository] (Windows); где не реализовано, экраны ждут сеть как раньше. null — ничего не сохранено,
 * гость или другой аккаунт.
 */
interface LastKnownLibrary {
    suspend fun lastHome(): List<Section>?
    suspend fun lastPlaylists(): List<PlaylistSummary>?
    /** Первая страница «Мне нравится», без продолжения. */
    suspend fun lastLiked(): List<Track>?
}

// ───────────── Аудиопоток (владелец: модуль auth/stream) ─────────────

data class StreamInfo(
    val videoId: String,
    val url: String,
    val itag: Int,
    val mimeType: String,
    val bitrate: Int,
    val contentLength: Long?,
    val durationMs: Long?,
    /** Момент (System.currentTimeMillis), после которого url недействителен. */
    val expiresAtMs: Long,
    /** Каким клиентом InnerTube получен (для диагностики). */
    val client: String,
    /** Заголовки, обязательные при загрузке url (User-Agent и т.п.). */
    val requestHeaders: Map<String, String> = emptyMap(),
    /** Range-запросы кусками (байт). Загрузка одним GET у YouTube ограничена скоростью воспроизведения. */
    val chunkSize: Long = 10L * 1024 * 1024,
    val loudnessDb: Float? = null,
)

class StreamUnavailableException(val attempts: List<StreamAttempt>) :
    Exception("Не удалось получить поток: " + attempts.joinToString { "${it.client}: ${it.error}" })

data class StreamAttempt(val client: String, val ok: Boolean, val error: String? = null, val itags: List<Int> = emptyList(), val rangeCheckOk: Boolean? = null, val timeMs: Long = 0)

interface StreamResolver {
    /** Цепочка клиентов с фолбэками; кэширует до expiresAtMs. */
    suspend fun resolve(videoId: String, quality: AudioQuality, forDownload: Boolean = false): StreamInfo
    /** Сбросить кэш (после 403 при загрузке). */
    fun invalidate(videoId: String)
    /** Прогнать все клиенты для диагностики (экран «Проверка воспроизведения»). */
    suspend fun diagnose(videoId: String): List<StreamAttempt>
    /** Заранее резолвит трек (следующий в очереди); ошибки глотаются. Плеер вызывает для следующего трека. */
    suspend fun prefetch(videoId: String, quality: AudioQuality) {}
    /** Альтернативный videoId, который реально играет вместо заблокированного в регионе [videoId]. */
    fun alternativeOf(videoId: String): String? = null
    /** Убрать трек из кэша резолва БЕЗ штрафа клиенту (смена выбора формата, не ошибка ссылки). */
    fun forget(videoId: String) {}
    /** Битрейт (бит/с) уже разрешённого потока трека, если он в кэше: для подписи кодека, когда Format плеера его не знает. */
    fun knownBitrate(videoId: String): Int? = null
}

/** Отправка прослушиваний в историю YouTube (videostatsPlaybackUrl). Владелец: auth/stream. */
interface PlaybackReporter {
    suspend fun reportStart(videoId: String)
    suspend fun reportProgress(videoId: String, positionMs: Long)
    suspend fun reportEnd(videoId: String, positionMs: Long)
}

// ───────────── Сеть (владелец: модуль player) ─────────────

interface NetworkMonitor {
    val isOnline: StateFlow<Boolean>
    val isWifi: StateFlow<Boolean>
}

// ───────────── Скачивание (владелец: модуль player) ─────────────

enum class DownloadStatus { QUEUED, DOWNLOADING, DONE, FAILED, PAUSED }

data class DownloadItem(
    val track: Track,
    val status: DownloadStatus,
    val progress: Float = 0f,
    val bytes: Long = 0,
    val quality: AudioQuality,
    val error: String? = null,
)

interface DownloadRepository {
    val downloads: StateFlow<List<DownloadItem>>
    fun status(videoId: String): Flow<DownloadStatus?>
    /** quality == null — взять из настроек (если там ASK, UI спрашивает до вызова). */
    suspend fun download(tracks: List<Track>, quality: AudioQuality? = null)
    suspend fun remove(videoIds: List<String>)
    suspend fun usedBytes(): Long
    /** Готовый файл трека или null. Используется плеером офлайн. */
    suspend fun localFile(videoId: String): File?
    /** Все скачанные треки (для офлайн-волны). */
    suspend fun downloadedTracks(): List<Track>
}

// ───────────── Настройки (владелец: модуль ui/settings) ─────────────

/** DARK — устаревшее значение (до появления «Чёрной»), читается как BLACK. */
enum class ThemeMode { DARK, LIGHT, SYSTEM, BLACK, AURA }

/** Клип на фоне: 720p — это 15–30 МБ на песню, поэтому по умолчанию только по Wi-Fi. */
enum class ClipMode { ALWAYS, WIFI_ONLY, OFF }

data class AppSettings(
    val streamQualityWifi: AudioQuality = AudioQuality.HIGH,
    val streamQualityMobile: AudioQuality = AudioQuality.NORMAL,
    /** null — «Спрашивать каждый раз». */
    val downloadQuality: AudioQuality? = AudioQuality.HIGH,
    val downloadWifiOnly: Boolean = true,
    /** 0 — без лимита. */
    val storageLimitMb: Int = 0,
    val autoDownloadLiked: Boolean = false,
    val sendHistoryToYoutube: Boolean = true,
    val theme: ThemeMode = ThemeMode.BLACK,
    val wave: WaveSettings = WaveSettings(),
    val onboardingDone: Boolean = false,
    /** Знакомство с приложением ([com.volna.music.ui.screens.onboarding.TourScreen]) пройдено или пропущено. */
    val tourDone: Boolean = false,
    /** Плавный переход между треками, секунды: 0 — выкл, 1..12. */
    val crossfadeSeconds: Int = 6,
    /** Умный режим: не смешивать соседние треки одного альбома. */
    val crossfadeSkipSameAlbum: Boolean = true,
    /** Экономия трафика на мобильной сети: буфер вперёд ≤15 с, мало предзагрузки. Выкл — на мобильной как на Wi-Fi. */
    val dataSaverMobile: Boolean = true,
    /** Клип на фоне вместо градиента (Android). */
    val clipMode: ClipMode = ClipMode.WIFI_ONLY,
    /** Новогоднее оформление поверх выбранной темы. */
    val newYear: Boolean = false,
    /** Вопрос о новогоднем оформлении при входе уже задавали. */
    val newYearAsked: Boolean = false,
    /** Год декабря зимы, после которой оформление уже выключалось само; 0 — ещё ни разу. */
    val newYearOffSeason: Int = 0,
    /** Можно ли спрашивать жанры артистов у Apple. Пока не [GenreConsent.YES], запросов нет. */
    val genreConsent: GenreConsent = GenreConsent.NOT_ASKED,
    /** Сколько раз вопрос о жанрах показывали: без ответа спрашиваем не больше двух раз. */
    val genreAsks: Int = 0,
)

enum class GenreConsent { NOT_ASKED, YES, NO }

interface SettingsRepository {
    val settings: StateFlow<AppSettings>

    /** false, пока настройки читаются с диска (до этого [settings] — значения по умолчанию). */
    val loaded: StateFlow<Boolean> get() = ALWAYS_LOADED
    suspend fun update(transform: (AppSettings) -> AppSettings)
}
