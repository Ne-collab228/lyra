package com.volna.music.ui.screens.diagnostics

import android.content.Context
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.volna.music.data.stream.StreamResolverExtras
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.StreamResolver
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.volna.music.BuildConfig
import javax.inject.Inject

/** 10 популярных треков разных жанров (в т.ч. русские хиты) для проверки. */
val DEFAULT_TRACKS = listOf(
    DiagTrack("dQw4w9WgXcQ", "Rick Astley — Never Gonna Give You Up"),
    DiagTrack("fJ9rUzIMcZQ", "Queen — Bohemian Rhapsody"),
    DiagTrack("FGBhQbmPwH8", "Daft Punk — One More Time"),
    DiagTrack("hTWKbfoikeg", "Nirvana — Smells Like Teen Spirit"),
    DiagTrack("JGwWNGJdvx8", "Ed Sheeran — Shape of You"),
    DiagTrack("rBrd_3VMC3c", "Louis Armstrong — What A Wonderful World"),
    DiagTrack("nj5nuYYrZvg", "Мумий Тролль — Владивосток 2000"),
    DiagTrack("b23AjeRBXSU", "t.A.T.u. — Нас не догонят"),
    DiagTrack("9LtaOKsbhBk", "Zivert — Life"),
    DiagTrack("4EfM6rPmxow", "Miyagi & Andy Panda — Minor"),
)

data class DiagUiState(
    val auth: AuthState = AuthState.Guest,
    val input: String = "",
    val inputError: Boolean = false,
    val playback: Boolean = true,
    val running: Boolean = false,
    val progress: String = "",
    val tracks: List<DiagTrack> = DEFAULT_TRACKS,
    val reports: List<TrackReport> = emptyList(),
    val showLogin: Boolean = false,
)

@HiltViewModel
class DiagnosticsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val auth: AuthRepository,
    resolver: StreamResolver,
    extras: StreamResolverExtras,
    http: OkHttpClient,
    private val player: com.volna.music.domain.PlayerController,
    waveDiagnostics: com.volna.music.wave.WaveDiagnostics,
) : ViewModel() {
    /** Раздел «Волна»: источники кандидатов, ошибки, доли слотов. */
    val wave: StateFlow<com.volna.music.wave.WaveDiagSnapshot> = waveDiagnostics.snapshot

    private val runner = DiagnosticsRunner(context, resolver, extras, http)
    private val _ui = MutableStateFlow(DiagUiState(auth = auth.state.value))
    val ui: StateFlow<DiagUiState> = _ui.asStateFlow()
    private var job: Job? = null

    init {
        viewModelScope.launch { auth.state.collect { s -> _ui.update { it.copy(auth = s) } } }
    }

    fun setInput(s: String) = _ui.update { it.copy(input = s, inputError = false) }
    fun setPlayback(b: Boolean) = _ui.update { it.copy(playback = b) }
    fun showLogin(b: Boolean) = _ui.update { it.copy(showLogin = b) }
    fun logout() { viewModelScope.launch { runCatching { auth.logout() } } }

    fun start() {
        if (job?.isActive == true) return
        val st = _ui.value
        var tracks = DEFAULT_TRACKS
        if (st.input.isNotBlank()) {
            val id = DiagnosticsReport.parseVideoId(st.input)
            if (id == null) { _ui.update { it.copy(inputError = true) }; return }
            if (tracks.none { it.videoId == id }) tracks = tracks + DiagTrack(id, "Свой трек")
        }
        _ui.update { it.copy(running = true, reports = emptyList(), tracks = tracks, progress = "Старт…") }
        // тест воспроизведения не должен звучать поверх основной музыки: ставим её на паузу и потом возобновляем
        val pausedMain = st.playback && player.state.value.isPlaying
        if (pausedMain) player.togglePlayPause()
        job = viewModelScope.launch {
            try {
                for ((i, t) in tracks.withIndex()) {
                    val r = runner.run(t, _ui.value.playback) { step -> _ui.update { it.copy(progress = "(${i + 1}/${tracks.size}) $step") } }
                    _ui.update { it.copy(reports = it.reports + r) }
                }
                _ui.update { it.copy(progress = "Готово") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(progress = "Сбой: ${e.message}") }
            } finally {
                if (pausedMain && !player.state.value.isPlaying) player.togglePlayPause()
                _ui.update { it.copy(running = false) }
            }
        }
    }

    fun stop() { job?.cancel() }

    private val crash = CrashReporter(java.io.File(context.filesDir, "crash/last_crash.txt"), BuildConfig.VERSION_NAME)
    private val _lastCrash = MutableStateFlow(crash.read())
    val lastCrash: StateFlow<String?> = _lastCrash.asStateFlow()
    fun clearCrash() { crash.clear(); _lastCrash.value = null }


    fun reportText(): String {
        val s = _ui.value
        val env = ReportEnv(
            device = "${Build.MANUFACTURER} ${Build.MODEL}",
            android = "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            appVersion = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?",
            loggedIn = s.auth is AuthState.LoggedIn,
            dateText = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date()),
        )
        val w = wave.value
        return DiagnosticsReport.build(env, s.reports, if (w.refillCount == 0 && w.served.isEmpty()) "" else w.reportText())
    }
}
