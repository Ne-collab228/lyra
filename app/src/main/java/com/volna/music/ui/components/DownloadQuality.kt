package com.volna.music.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.selection.selectable
import com.volna.music.domain.model.AudioQuality
import com.volna.music.domain.model.Track

val AudioQuality.title: String
    get() = when (this) {
        AudioQuality.LOW -> "Низкое"
        AudioQuality.NORMAL -> "Обычное"
        AudioQuality.HIGH -> "Высокое"
        AudioQuality.MAX -> "Максимальное"
    }

/** Примерный расход, МБ в минуту. */
val AudioQuality.mbPerMinute: Double
    get() = when (this) {
        AudioQuality.LOW -> 0.4
        AudioQuality.NORMAL -> 1.0
        AudioQuality.HIGH -> 1.2
        AudioQuality.MAX -> 1.9
    }

val AudioQuality.hint: String
    get() = when (this) {
        AudioQuality.LOW -> "Экономит трафик и память"
        AudioQuality.NORMAL -> "Баланс качества и размера"
        AudioQuality.HIGH -> "Чистый звук (рекомендуется)"
        AudioQuality.MAX -> "Лучшее, что есть в источнике"
    }

object DownloadEstimate {
    /** Для треков без известной длительности считаем 3,5 минуты. */
    private const val DEFAULT_MS = 210_000L

    fun bytes(tracks: List<Track>, quality: AudioQuality): Long {
        val minutes = tracks.sumOf { (it.durationMs ?: DEFAULT_MS) / 60_000.0 }
        return (minutes * quality.mbPerMinute * 1024 * 1024).toLong()
    }

    fun text(tracks: List<Track>, quality: AudioQuality): String = "≈ " + formatBytes(bytes(tracks, quality))
}

@Composable
fun DownloadQualityDialog(
    tracks: List<Track>,
    title: String,
    onConfirm: (AudioQuality) -> Unit,
    onDismiss: () -> Unit,
) {
    var selected by remember { mutableStateOf(AudioQuality.HIGH) }
    AlertDialog(
        modifier = Modifier.popIn(),
        onDismissRequest = onDismiss,
        title = { Text("Качество загрузки") },
        text = {
            Column {
                Text(
                    (if (title.isNotBlank()) "$title · " else "") + tracksCountText(tracks.size),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.padding(4.dp))
                AudioQuality.entries.forEach { q ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected == q, role = Role.RadioButton, onClick = { selected = q })
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected == q, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(q.title, style = MaterialTheme.typography.titleMedium)
                            Text(q.hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(
                            DownloadEstimate.text(tracks, q), style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(selected) }) { Text("Скачать") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}
