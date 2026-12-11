package com.volna.music.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.volna.music.domain.NetworkMonitor
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** Нет сети (используется плеером и загрузчиком). */
class OfflineException(message: String = "Нет подключения к сети") : IOException(message)

/** Результат классификации сети: онлайн ли и «безлимитная» ли (Wi-Fi/Ethernet без метки metered). */
data class NetworkKind(val online: Boolean, val wifi: Boolean) {
    companion object {
        val OFFLINE = NetworkKind(false, false)

        fun classify(hasInternet: Boolean, transportWifi: Boolean, transportEthernet: Boolean, notMetered: Boolean): NetworkKind {
            if (!hasInternet) return OFFLINE
            // Точка доступа с телефона — Wi-Fi, но metered: для настроек качества это «мобильная сеть».
            return NetworkKind(online = true, wifi = (transportWifi || transportEthernet) && notMetered)
        }
    }
}

@Singleton
class NetworkMonitorImpl @Inject constructor(
    @ApplicationContext context: Context,
) : NetworkMonitor {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val _online = MutableStateFlow(false)
    private val _wifi = MutableStateFlow(false)
    override val isOnline: StateFlow<Boolean> = _online.asStateFlow()
    override val isWifi: StateFlow<Boolean> = _wifi.asStateFlow()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = apply(kindOf(caps))
        override fun onLost(network: Network) = apply(NetworkKind.OFFLINE)
        override fun onUnavailable() = apply(NetworkKind.OFFLINE)
    }

    init {
        apply(cm?.getNetworkCapabilities(cm.activeNetwork)?.let(::kindOf) ?: NetworkKind.OFFLINE)
        runCatching { cm?.registerDefaultNetworkCallback(callback) }
    }

    private fun apply(kind: NetworkKind) {
        _online.value = kind.online
        _wifi.value = kind.wifi
    }

    private fun kindOf(c: NetworkCapabilities) = NetworkKind.classify(
        hasInternet = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
        transportWifi = c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
        transportEthernet = c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
        notMetered = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
    )
}
