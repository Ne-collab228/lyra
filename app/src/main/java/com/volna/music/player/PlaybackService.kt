package com.volna.music.player

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.media3.common.Player
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.volna.music.R
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Фоновое воспроизведение: уведомление с кнопками, экран блокировки, гарнитуры, Bluetooth.
 * Плеер и очередь живут в [PlayerControllerImpl]; здесь только MediaSession поверх него.
 */
@AndroidEntryPoint
class PlaybackService : MediaSessionService() {

    @Inject lateinit var controller: PlayerControllerImpl

    private var mediaSession: MediaSession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this).build().also { it.setSmallIcon(R.drawable.player_ic_stat_note) },
        )
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        val activity = launch?.let {
            it.putExtra(com.volna.music.MainActivity.EXTRA_FROM_NOTIFICATION, true)
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val builder = MediaSession.Builder(this, controller.sessionPlayer).setCallback(SessionCallback())
        if (activity != null) builder.setSessionActivity(activity)
        val session = builder.build()
        mediaSession = session
        controller.attachSession(session)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    /** Пользователь смахнул приложение: если музыка не играет — сервис не нужен. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!controller.isPlayingOrWillPlay()) {
            controller.pauseForServiceStop()
            stopSelf()
        }
    }

    override fun onDestroy() {
        controller.onServiceDestroyed()
        controller.attachSession(null)
        mediaSession?.release()
        mediaSession = null
        scope.cancel()
        super.onDestroy()
    }

    private inner class SessionCallback : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            // Кастомные LIKE/DISLIKE — только своему приложению и системному уведомлению; остальным — транспорт.
            android.util.Log.d(TAG, "onConnect: " + controller.packageName)
            val trusted = controller.packageName == packageName || session.isMediaNotificationController(controller)
            val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().apply {
                if (trusted) {
                    add(SessionCommand(PlayerControllerImpl.ACTION_LIKE, Bundle.EMPTY))
                    add(SessionCommand(PlayerControllerImpl.ACTION_DISLIKE, Bundle.EMPTY))
                }
            }.build()
            // Очередь меняет только наше приложение (PlayerController), внешним контроллерам — транспорт.
            val playerCommands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                .remove(Player.COMMAND_SET_MEDIA_ITEM)
                .build()
            return MediaSession.ConnectionResult.accept(sessionCommands, playerCommands)
        }

        override fun onCustomCommand(
            session: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            android.util.Log.d(TAG, "onCustomCommand: " + controllerInfo.packageName)
            val trusted = controllerInfo.packageName == packageName || session.isMediaNotificationController(controllerInfo)
            if (!trusted) return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_PERMISSION_DENIED))
            when (customCommand.customAction) {
                PlayerControllerImpl.ACTION_LIKE -> controller.toggleLikeCurrent()
                PlayerControllerImpl.ACTION_DISLIKE -> controller.dislikeCurrent()
                else -> return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED))
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onMediaButtonEvent(session: MediaSession, controllerInfo: MediaSession.ControllerInfo, intent: Intent): Boolean {
            @Suppress("DEPRECATION")
            val key = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT)
            val toggle = key?.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || key?.keyCode == KeyEvent.KEYCODE_HEADSETHOOK
            if (toggle && key?.action == KeyEvent.ACTION_DOWN && key.repeatCount == 0 && controller.toggleWhileWaiting()) return true
            return super.onMediaButtonEvent(session, controllerInfo, intent)
        }

        /** Кнопка гарнитуры после смерти процесса: отдаём сохранённую очередь с позицией. */
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            scope.launch {
                controller.awaitRestored()
                val r = controller.resumptionItems()
                if (r == null) future.setException(UnsupportedOperationException("Нет сохранённой очереди"))
                else future.set(MediaSession.MediaItemsWithStartPosition(r.first, r.second, r.third))
            }
            return future
        }
    }
}

private const val TAG = "PlaybackService"
