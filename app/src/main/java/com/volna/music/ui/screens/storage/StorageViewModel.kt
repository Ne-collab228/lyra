package com.volna.music.ui.screens.storage

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.volna.music.data.storage.DownloadedFile
import com.volna.music.data.storage.QualityUsage
import com.volna.music.data.storage.StorageBreakdown
import com.volna.music.data.storage.StorageCategory
import com.volna.music.data.storage.StorageManager
import com.volna.music.data.storage.StorageVolume
import com.volna.music.domain.DownloadRepository
import com.volna.music.domain.DownloadStatus
import com.volna.music.domain.PlayerController
import com.volna.music.domain.QueueSource
import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.Track
import com.volna.music.ui.navigation.NowPlaying
import com.volna.music.domain.SettingsRepository
import com.volna.music.domain.WaveEngine
import com.volna.music.ui.components.formatBytes
import com.volna.music.ui.components.tracksCountText
import com.volna.music.ui.components.userMessage
import com.volna.music.ui.navigation.UiCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

/** Ход переноса скачанного на другой том. */
@Immutable
data class MoveProgress(val volume: String, val copied: Long, val total: Long) {
    val fraction: Float get() = if (total <= 0) 0f else (copied.toFloat() / total).coerceIn(0f, 1f)
}

@Immutable
data class StorageUi(
    /** null — первый подсчёт ещё идёт. */
    val breakdown: StorageBreakdown? = null,
    val downloads: List<DownloadedFile> = emptyList(),
    val byQuality: List<QualityUsage> = emptyList(),
    val streamLimitBytes: Long = 512L * 1024 * 1024,
    val downloadLimitMb: Int = 0,
    val volumes: List<StorageVolume> = emptyList(),
    /** Корень загрузок; null — внутренняя память. */
    val downloadRoot: File? = null,
    val move: MoveProgress? = null,
    val clearing: Set<StorageCategory> = emptySet(),
    /** Есть загрузки в очереди/идут — переносить файлы сейчас нельзя. */
    val activeDownloads: Boolean = false,
) {
    val downloadBytes: Long get() = breakdown?.of(StorageCategory.DOWNLOADS) ?: 0L
}

@HiltViewModel
class StorageViewModel @Inject constructor(
    private val manager: StorageManager,
    private val settings: SettingsRepository,
    private val downloadRepo: DownloadRepository,
    private val wave: WaveEngine,
    private val coordinator: UiCoordinator,
) : ViewModel() {

    private val state = MutableStateFlow(StorageUi(downloadLimitMb = settings.settings.value.storageLimitMb, streamLimitBytes = manager.streamLimitBytes))
    val ui: StateFlow<StorageUi> = state.asStateFlow()

    init {
        refresh()
        settings.settings.onEach { s -> state.update { it.copy(downloadLimitMb = s.storageLimitMb) } }.launchIn(viewModelScope)
        @OptIn(FlowPreview::class)
        downloadRepo.downloads.drop(1).debounce(800).onEach { refresh() }.launchIn(viewModelScope)
    }

    /** Пересчёт в фоне: цифры в UI обновляются, когда готовы, экран не блокируется. */
    private var refreshJob: Job? = null

    fun refresh() {
        refreshJob?.cancel() // параллельные пересчёты не копятся: актуален последний
        refreshJob = viewModelScope.launch {
            val (volumes, root) = withContext(Dispatchers.IO) {
                runCatching { manager.volumes() }.getOrDefault(emptyList()) to manager.currentRoot()
            }
            val snap = runCatching { manager.scan() }.getOrNull()
            ensureActive()
            val active = downloadRepo.downloads.value.any { it.status != DownloadStatus.DONE && it.status != DownloadStatus.FAILED }
            state.update {
                it.copy(
                    breakdown = snap?.breakdown ?: it.breakdown, downloads = snap?.downloads ?: it.downloads,
                    byQuality = snap?.byQuality ?: it.byQuality, volumes = volumes,
                    downloadRoot = root, streamLimitBytes = manager.streamLimitBytes, activeDownloads = active,
                )
            }
        }
    }

    fun clear(category: StorageCategory) {
        if (category in state.value.clearing) return
        state.update { it.copy(clearing = it.clearing + category) }
        viewModelScope.launch {
            val freed = runCatching {
                when (category) {
                    StorageCategory.DOWNLOADS -> { manager.deleteAllDownloads(); null }
                    StorageCategory.APP_DATA -> { wave.resetProfile(); null }
                    else -> manager.clear(category)
                }
            }
            freed.onSuccess { coordinator.message(if (it != null) "Освобождено ${formatBytes(it)}" else if (category == StorageCategory.APP_DATA) "Статистика волны сброшена" else "Скачанное удалено") }
                .onFailure { coordinator.message("Не удалось очистить: ${it.userMessage()}") }
            state.update { it.copy(clearing = it.clearing - category) }
            refresh()
        }
    }

    fun setStreamLimit(bytes: Long) {
        state.update { it.copy(streamLimitBytes = bytes) }
        viewModelScope.launch {
            runCatching { manager.setStreamLimit(bytes) }.onFailure { coordinator.message("Не удалось применить лимит: ${it.userMessage()}") }
            refresh()
        }
    }

    fun setDownloadLimit(mb: Int) {
        viewModelScope.launch {
            runCatching { settings.update { it.copy(storageLimitMb = mb) } }
                .onFailure { coordinator.message("Не удалось сохранить настройки: ${it.userMessage()}") }
        }
    }

    /** [move] — перенести уже скачанное; иначе новое место только для новых загрузок. */
    fun setLocation(volume: StorageVolume, move: Boolean) {
        if (state.value.move != null) return
        if (state.value.activeDownloads) {
            coordinator.message("Дождитесь окончания загрузок, чтобы сменить место хранения")
            return
        }
        viewModelScope.launch {
            state.update { it.copy(move = MoveProgress(volume.label, 0, 0)) }
            runCatching {
                if (move) manager.moveDownloads(volume.root) { c, t -> state.update { s -> s.copy(move = MoveProgress(volume.label, c, t)) } }
                else manager.setDownloadRootOnly(volume.root)
            }.onSuccess { coordinator.message(if (move) "Скачанное перенесено: ${volume.label}" else "Новые загрузки: ${volume.label}") }
                .onFailure { coordinator.message("Не удалось перенести: ${it.userMessage()}") }
            state.update { it.copy(move = null) }
            refresh()
        }
    }
}

/** Порядок списка скачанного. */
enum class DownloadSort(val label: String) { SIZE("Размер"), DATE("Дата"), TITLE("Название") }

@Immutable
data class DownloadsUi(
    val tracks: List<DownloadedFile> = emptyList(),
    val loaded: Boolean = false,
    val sort: DownloadSort = DownloadSort.DATE,
    val selected: Set<String> = emptySet(),
) {
    val sorted: List<DownloadedFile>
        get() = when (sort) {
            DownloadSort.SIZE -> tracks.sortedByDescending { it.bytes }
            DownloadSort.DATE -> tracks.sortedByDescending { it.addedAt }
            DownloadSort.TITLE -> tracks.sortedBy { it.title.lowercase() }
        }
    val selecting: Boolean get() = selected.isNotEmpty()
    val selectedBytes: Long get() = tracks.filter { it.videoId in selected }.sumOf { it.bytes }
    val totalBytes: Long get() = tracks.sumOf { it.bytes }
}

@HiltViewModel
class StorageDownloadsViewModel @Inject constructor(
    private val manager: StorageManager,
    private val coordinator: UiCoordinator,
    private val downloadRepo: DownloadRepository,
    private val player: PlayerController,
) : ViewModel() {
    private val state = MutableStateFlow(DownloadsUi())
    val ui: StateFlow<DownloadsUi> = state.asStateFlow()

    /** Для подсветки текущего трека. */
    val now: StateFlow<NowPlaying> = player.state
        .map { NowPlaying(it.current?.videoId, it.isPlaying) }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), NowPlaying())

    init { refresh() }

    /** Играет нажатый трек; очередь — весь список в показанном порядке. */
    fun play(videoId: String) {
        val known = downloadRepo.downloads.value.associate { it.track.videoId to it.track }
        val list = state.value.sorted.map { f ->
            known[f.videoId] ?: Track(f.videoId, f.title, artists = listOf(ArtistRef(null, f.artist)), thumbnailUrl = f.coverUrl)
        }
        val i = list.indexOfFirst { it.videoId == videoId }
        if (i >= 0) player.playQueue(list, i, QueueSource.Downloads)
    }

    fun refresh() {
        viewModelScope.launch {
            val list = runCatching { manager.downloadedFiles() }.getOrDefault(emptyList())
            state.update { it.copy(tracks = list, loaded = true, selected = it.selected.filter { id -> list.any { t -> t.videoId == id } }.toSet()) }
        }
    }

    fun sort(s: DownloadSort) = state.update { it.copy(sort = s) }

    fun toggle(id: String) = state.update { it.copy(selected = if (id in it.selected) it.selected - id else it.selected + id) }

    fun selectAll() = state.update { it.copy(selected = it.tracks.map { t -> t.videoId }.toSet()) }

    fun clearSelection() = state.update { it.copy(selected = emptySet()) }

    fun delete(ids: Set<String>) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            runCatching { manager.deleteDownloads(ids.toList()) }
                .onSuccess { coordinator.message("Удалено: ${tracksCountText(ids.size)}") }
                .onFailure { coordinator.message("Не удалось удалить: ${it.userMessage()}") }
            state.update { it.copy(selected = it.selected - ids) }
            refresh()
        }
    }
}
