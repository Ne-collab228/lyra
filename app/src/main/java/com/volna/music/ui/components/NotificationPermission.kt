package com.volna.music.ui.components

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val PREFS = "volna_ui_flags"
private const val KEY_ASKED = "notifications_asked"

/** Включены ли уведомления приложения (пересчитывается при возврате на экран, например из системных настроек). */
@Composable
fun rememberNotificationsEnabled(): State<Boolean> {
    val context = LocalContext.current
    val state = remember { mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled()) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) state.value = NotificationManagerCompat.from(context).areNotificationsEnabled()
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    return state
}

/** Открыть системные настройки уведомлений приложения. */
fun openNotificationSettings(context: Context) {
    val i = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(i) }
}

/**
 * Android 13+: объясняет, зачем нужны уведомления, и запрашивает POST_NOTIFICATIONS — один раз, когда
 * [ready] (после онбординга и первого воспроизведения/загрузки). При отказе подсказка живёт в настройках.
 */
@Composable
fun NotificationPermissionPrompt(ready: Boolean) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val context = LocalContext.current
    var show by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    LaunchedEffect(ready) {
        if (!ready) return@LaunchedEffect
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val asked = withContext(Dispatchers.IO) { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ASKED, false) }
        if (!granted && !asked) show = true
    }
    if (!show) return

    fun markAsked() {
        show = false
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ASKED, true).apply()
    }
    AlertDialog(
        modifier = androidx.compose.ui.Modifier.popIn(),
        onDismissRequest = { markAsked() },
        title = { Text("Включить уведомления?") },
        text = { Text("Они нужны, чтобы управлять музыкой из шторки и с экрана блокировки и видеть ход загрузок. Это можно изменить в настройках.") },
        confirmButton = { TextButton(onClick = { markAsked(); launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Разрешить") } },
        dismissButton = { TextButton(onClick = { markAsked() }) { Text("Не сейчас") } },
    )
}
