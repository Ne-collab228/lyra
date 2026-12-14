package com.volna.music.ui.screens.home

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.volna.music.domain.PlayerController
import com.volna.music.domain.QueueSource
import com.volna.music.domain.SettingsRepository
import com.volna.music.domain.WaveEngine
import com.volna.music.domain.WaveSeed
import com.volna.music.domain.WaveSettings
import com.volna.music.domain.model.LikeStatus
import com.volna.music.domain.PlayerState
import com.volna.music.ui.components.userMessage
import com.volna.music.ui.navigation.UiCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@Immutable
data class WaveUi(
    val settings: WaveSettings = WaveSettings(),
    /** Сейчас играет волна (источник очереди — QueueSource.Wave). */
    val active: Boolean = false,
    val playing: Boolean = false,
    val loading: Boolean = false,
    val trackTitle: String? = null,
    val trackArtist: String? = null,
    /** videoId текущего трека волны (для реакции на смену лайка именно этого трека). */
    val trackId: String? = null,
    /** Оценка текущего трека волны из единого хранилища лайков. */
    val like: LikeStatus = LikeStatus.NONE,
    val offline: Boolean = false,
    val error: String? = null,
)

/**
 * Состояние и управление «Моей волной». Один экземпляр на Activity — им пользуются
 * главный экран, плеер и шторка настроек.
 */
@HiltViewModel
class WaveViewModel @Inject constructor(
    private val player: PlayerController,
    private val wave: WaveEngine,
    private val settings: SettingsRepository,
    private val coordinator: UiCoordinator,
) : ViewModel() {

    val ui: StateFlow<WaveUi> = combine(settings.settings, wave.state, player.state, coordinator.likes) { s, w, p, likes ->
        waveUiOf(s.wave, w.loading, w.offline, w.error, p, p.current?.let { coordinator.effectiveLike(it, likes) } ?: LikeStatus.NONE)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), WaveUi(settings = settings.settings.value.wave))

    private var applyJob: Job? = null

    /** Последние параметры, включая ещё не сохранённые: быстрые тапы по чипам не должны терять друг друга. */
    private var latest: WaveSettings = settings.settings.value.wave

    /** Кнопка play/pause в hero: запускает волну или переключает паузу. */
    fun playPause() {
        val u = ui.value
        if (u.active) player.togglePlayPause() else player.playWave(WaveSeed.MyWave, u.settings)
    }

    /** Применяется сразу: сохраняем и, если волна играет, перезапускаем с задержкой 400 мс (debounce). */
    fun update(transform: (WaveSettings) -> WaveSettings) {
        val next = transform(latest)
        latest = next
        viewModelScope.launch { guarded("Не удалось сохранить настройки волны") { settings.update { it.copy(wave = next) } } }
        applyJob?.cancel()
        applyJob = viewModelScope.launch {
            delay(APPLY_DEBOUNCE_MS)
            if (ui.value.active) guarded("Не удалось применить настройки волны") { wave.updateSettings(latest) }
        }
    }

    fun reset() = update { WaveSettings() }

    init {
        // Внешние изменения (например, другим экраном) подхватываем, пока нет своих незавершённых правок.
        viewModelScope.launch {
            settings.settings.collect { if (applyJob?.isActive != true) latest = it.wave }
        }
    }

    /** «Применить и слушать»: перезапустить волну с текущими параметрами. */
    fun applyAndListen() {
        applyJob?.cancel()
        player.playWave(WaveSeed.MyWave, latest)
    }

    fun shake() {
        viewModelScope.launch { guarded("Не удалось перемешать волну") { wave.shake() } }
    }

    private suspend fun guarded(prefix: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            coordinator.message("$prefix: ${e.userMessage()}")
        }
    }

    companion object {
        const val APPLY_DEBOUNCE_MS = 400L

        /**
         * Состояние карточки. «Играет волна» — только по источнику очереди плеера (любой запуск волны:
         * с главной, из шторки, после восстановления), а не по seed/настройкам. Другой источник — карточка спокойна.
         */
        internal fun waveUiOf(
            settings: WaveSettings, loading: Boolean, offline: Boolean, error: String?, p: PlayerState, like: LikeStatus,
        ): WaveUi {
            val active = p.source is QueueSource.Wave && p.current != null
            return WaveUi(
                settings = settings,
                active = active,
                playing = active && p.isPlaying,
                loading = loading || (active && p.isBuffering),
                trackTitle = if (active) p.current?.title else null,
                trackArtist = if (active) p.current?.artistsText else null,
                trackId = if (active) p.current?.videoId else null,
                like = if (active) like else LikeStatus.NONE,
                offline = offline,
                error = error,
            )
        }
    }
}
