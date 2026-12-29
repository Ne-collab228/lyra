package com.volna.music.player.clip

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Looper
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.Clock
import com.volna.music.domain.ClipMode
import com.volna.music.domain.ClipResolver
import com.volna.music.domain.NetworkMonitor
import com.volna.music.domain.PlayerController
import com.volna.music.domain.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import javax.inject.Inject

/**
 * Связывает [ClipController] с приложением: настройка, сеть, энергосбережение и что сейчас играет.
 * «На экране ли приложение» и «есть ли где показывать» сообщает сам экран (ClipBackdrop.kt).
 */
@HiltViewModel
class ClipViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    resolver: ClipResolver,
    http: OkHttpClient,
    player: PlayerController,
    settings: SettingsRepository,
    network: NetworkMonitor,
    health: ClipHealth,
) : ViewModel() {

    internal val controller = ClipController(
        resolver, player.asClipAudio(), ExoClipEngine(context, http), viewModelScope, Clock.DEFAULT, Looper.getMainLooper(),
        health = health,
    )

    private val power = context.getSystemService(PowerManager::class.java)
    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = applyPowerSave()
    }

    private val stopWatchingScreen: () -> Unit

    init {
        stopWatchingScreen = watchScreen(context) { on -> controller.setConditions { it.copy(screenOn = on) } }
        ContextCompat.registerReceiver(
            context, powerReceiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        applyPowerSave()
        viewModelScope.launch {
            // пока настройки читаются с диска, считаем клип выключенным: вдруг он выключен пользователем
            combine(settings.settings, settings.loaded) { s, loaded -> if (loaded) s.clipMode else ClipMode.OFF }
                .distinctUntilChanged()
                .collect { mode -> controller.setConditions { it.copy(mode = mode) } }
        }
        viewModelScope.launch {
            combine(network.isOnline, network.isWifi) { online, wifi -> online to wifi }
                .collect { (online, wifi) -> controller.setConditions { it.copy(online = online, wifi = wifi) } }
        }
        viewModelScope.launch { player.state.collect { controller.onAudio(it.current, it.isBuffering) } }
    }

    private fun applyPowerSave() {
        val on = power?.isPowerSaveMode == true
        controller.setConditions { it.copy(powerSave = on) }
    }

    override fun onCleared() {
        runCatching { context.unregisterReceiver(powerReceiver) }
        runCatching { stopWatchingScreen() }
        controller.release()
    }
}

/**
 * Погашенный экран: [onChange] вызывается сразу с текущим состоянием и на каждое изменение, не дожидаясь,
 * пока система остановит экран приложения. Возвращает отписку.
 */
internal fun watchScreen(context: Context, onChange: (Boolean) -> Unit): () -> Unit {
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = onChange(intent?.action != Intent.ACTION_SCREEN_OFF)
    }
    val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON) }
    ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    onChange(context.getSystemService(PowerManager::class.java)?.isInteractive != false)
    return { context.unregisterReceiver(receiver) }
}

/** Точная позиция есть у настоящего плеера; у подмен в тестах — из состояния. */
private fun PlayerController.asClipAudio(): ClipAudio = this as? ClipAudio ?: object : ClipAudio {
    override val audioPositionMs: Long get() = state.value.positionMs
    override val audioAdvancing: Boolean get() = state.value.isPlaying && !state.value.isBuffering
    override val audioBufferedAheadMs: Long get() = state.value.let { it.bufferedMs - it.positionMs }.coerceAtLeast(0)
    override val audioFullyBuffered: Boolean get() = state.value.let { it.durationMs > 0 && it.bufferedMs >= it.durationMs - 500 }
}
