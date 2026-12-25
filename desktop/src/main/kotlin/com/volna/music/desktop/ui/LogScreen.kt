package com.volna.music.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.volna.music.desktop.AppPaths
import com.volna.music.ui.components.ScreenTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Последние строки журнала (секреты в нём уже вырезаны при записи). */
@Composable
fun LogScreen(onBack: () -> Unit) {
    var lines by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(Unit) {
        lines = withContext(Dispatchers.IO) {
            runCatching { File(AppPaths.logsDir, "lyra.log").takeIf { it.exists() }?.readLines()?.takeLast(400)?.reversed() }.getOrNull().orEmpty()
        }
    }
    Column(Modifier.fillMaxSize().padding(24.dp)) {
        ScreenTitle("Журнал работы")
        Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onBack) { Text("Назад") }
            OutlinedButton(onClick = { openLogsFolder() }) { Text("Открыть папку журнала") }
        }
        if (lines.isEmpty()) Text("Журнал пока пуст.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(Modifier.fillMaxWidth()) {
            items(lines) { Text(it, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}
