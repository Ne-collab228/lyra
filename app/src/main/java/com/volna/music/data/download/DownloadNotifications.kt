package com.volna.music.data.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import com.volna.music.R

/** Уведомление прогресса загрузок (foreground-уведомление WorkManager). */
object DownloadNotifications {
    const val CHANNEL_ID = "volna_downloads"

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, context.getString(R.string.player_channel_downloads), NotificationManager.IMPORTANCE_LOW),
            )
        }
    }

    /** @param progress 0..100 или null — неопределённый прогресс; @param waiting сколько треков ещё в очереди. */
    fun build(context: Context, title: String, progress: Int?, waiting: Int): Notification {
        ensureChannel(context)
        val b = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.player_ic_stat_note)
            .setContentTitle(context.getString(R.string.player_download_title))
            .setContentText(title)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setProgress(100, progress ?: 0, progress == null)
        if (waiting > 0) b.setSubText(context.getString(R.string.player_download_left, waiting))
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            it.putExtra(com.volna.music.MainActivity.EXTRA_FROM_NOTIFICATION, true)
            b.setContentIntent(
                android.app.PendingIntent.getActivity(context, 1, it, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT),
            )
        }
        return b.build()
    }
}
