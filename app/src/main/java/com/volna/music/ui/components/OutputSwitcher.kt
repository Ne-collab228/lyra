package com.volna.music.ui.components

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.ui.graphics.vector.ImageVector
import com.volna.music.domain.AudioOutput
import com.volna.music.domain.AudioOutputKind

val AudioOutput?.icon: ImageVector
    get() = when (this?.kind) {
        AudioOutputKind.BLUETOOTH -> Icons.Rounded.Bluetooth
        AudioOutputKind.WIRED -> Icons.Rounded.Headphones
        AudioOutputKind.USB -> Icons.Rounded.Usb
        AudioOutputKind.OTHER -> Icons.Rounded.Speaker
        AudioOutputKind.SPEAKER, null -> Icons.Rounded.PhoneAndroid
    }

private const val ACTION_MEDIA_OUTPUT_DIALOG = "com.android.systemui.action.LAUNCH_MEDIA_OUTPUT_DIALOG"

/**
 * Открывает системный переключатель вывода звука. По порядку:
 * 1) диалог Output Switcher из SystemUI (Android 11+, тот же, что в шторке медиа);
 * 2) системная панель громкости (в ней на Android 11+ тоже есть выбор устройства);
 * 3) настройки Bluetooth.
 */
fun openOutputSwitcher(context: Context) {
    val pm = context.packageManager
    val dialog = Intent(ACTION_MEDIA_OUTPUT_DIALOG)
        .setPackage("com.android.systemui")
        .putExtra("package_name", context.packageName)
    val hasDialog = runCatching { pm.queryBroadcastReceivers(dialog, 0).isNotEmpty() }.getOrDefault(false)
    if (hasDialog && runCatching { context.sendBroadcast(dialog) }.isSuccess) return

    val panel = Intent(Settings.Panel.ACTION_VOLUME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (runCatching { context.startActivity(panel) }.isSuccess) return

    runCatching {
        context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
