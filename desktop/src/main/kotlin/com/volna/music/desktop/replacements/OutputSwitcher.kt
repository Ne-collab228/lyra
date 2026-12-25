// ДЕСКТОПНАЯ ЗАМЕНА app/.../ui/components/OutputSwitcher.kt: значки типов вывода те же, «переключатель» открывает параметры звука Windows.
package com.volna.music.ui.components

import android.content.Context
import android.content.Intent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Headphones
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
        AudioOutputKind.OTHER, AudioOutputKind.SPEAKER, null -> Icons.Rounded.Speaker
    }

/** Открывает «Параметры → Система → Звук» Windows. */
fun openOutputSwitcher(context: Context) {
    context.startActivity(Intent(Intent.ACTION_VIEW).also { it.dataString = "ms-settings:sound" })
}
