package com.volna.music.desktop.data

import com.volna.music.domain.DownloadItem
import com.volna.music.domain.DownloadRepository
import com.volna.music.domain.DownloadStatus
import com.volna.music.domain.NetworkMonitor
import com.volna.music.domain.model.AudioQuality
import com.volna.music.domain.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

/** Скачивания на desktop не поддерживаются: репозиторий всегда пуст, остальной код работает как «ничего не скачано». */
class NoDownloads : DownloadRepository {
    override val downloads: StateFlow<List<DownloadItem>> = MutableStateFlow(emptyList())
    override fun status(videoId: String): Flow<DownloadStatus?> = flowOf(null)
    override suspend fun download(tracks: List<Track>, quality: AudioQuality?) {}
    override suspend fun remove(videoIds: List<String>) {}
    override suspend fun usedBytes(): Long = 0
    override suspend fun localFile(videoId: String): File? = null
    override suspend fun downloadedTracks(): List<Track> = emptyList()
}

/**
 * Сеть: раз в 15 с (и сразу при старте) проверяет TCP-соединение с music.youtube.com:443. Wi-Fi/мобильная сеть на desktop
 * не различаются: считаем «Wi-Fi», то есть без экономии трафика.
 */
class DesktopNetworkMonitor(scope: CoroutineScope) : NetworkMonitor {
    private val _online = MutableStateFlow(true)
    override val isOnline: StateFlow<Boolean> = _online.asStateFlow()
    override val isWifi: StateFlow<Boolean> = MutableStateFlow(true).asStateFlow()

    init {
        scope.launch(Dispatchers.IO) {
            var failures = 0
            while (isActive) {
                val ok = runCatching { Socket().use { it.connect(InetSocketAddress("music.youtube.com", 443), 4_000) } }.isSuccess
                // один сбой подряд не считаем обрывом
                failures = if (ok) 0 else failures + 1
                _online.value = failures < 2
                delay(15_000)
            }
        }
    }
}
