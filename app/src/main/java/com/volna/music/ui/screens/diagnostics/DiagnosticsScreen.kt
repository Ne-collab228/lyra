package com.volna.music.ui.screens.diagnostics

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.volna.music.domain.AuthState
import com.volna.music.ui.screens.login.LoginScreen

/** «Проверка воспроизведения». Владелец: модуль auth/stream. Сигнатуру не менять — её вызывает навигация. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(onBack: () -> Unit) {
    val vm: DiagnosticsViewModel = hiltViewModel()
    val ui by vm.ui.collectAsState()
    val wave by vm.wave.collectAsState()
    val ctx = LocalContext.current
    val lastCrash by vm.lastCrash.collectAsState()

    if (ui.showLogin) {
        LoginScreen(onDone = { vm.showLogin(false) })
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Проверка воспроизведения") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад") } },
            )
        },
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        val a = ui.auth
                        Column(Modifier.weight(1f)) {
                            Text(if (a is AuthState.LoggedIn) "Вход выполнен" else "Гость (без входа)", style = MaterialTheme.typography.titleSmall)
                            if (a is AuthState.LoggedIn) Text(listOfNotNull(a.account.name, a.account.email).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                        }
                        if (a is AuthState.LoggedIn) OutlinedButton(onClick = { vm.logout() }) { Text("Выйти") }
                        else Button(onClick = { vm.showLogin(true) }) { Text("Войти") }
                    }
                }
            }
            lastCrash?.let { crashText ->
                item {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Последний сбой", style = MaterialTheme.typography.titleSmall)
                            Text(
                                crashText.take(1500), fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = {
                                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("Lyra · сбой", crashText))
                                    Toast.makeText(ctx, "Скопировано", Toast.LENGTH_SHORT).show()
                                }) { Text("Скопировать") }
                                OutlinedButton(onClick = {
                                    val send = android.content.Intent(android.content.Intent.ACTION_SEND)
                                        .setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, crashText)
                                    ctx.startActivity(android.content.Intent.createChooser(send, "Поделиться").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                                }) { Text("Поделиться") }
                                OutlinedButton(onClick = vm::clearCrash) { Text("Очистить") }
                            }
                        }
                    }
                }
            }
            item {
                WaveDiagCard(wave) {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Lyra · волна", vm.reportText()))
                    Toast.makeText(ctx, "Отчёт скопирован", Toast.LENGTH_SHORT).show()
                }
            }
            item {
                OutlinedTextField(
                    value = ui.input,
                    onValueChange = vm::setInput,
                    label = { Text("Ссылка или ID трека (необязательно)") },
                    isError = ui.inputError,
                    supportingText = { if (ui.inputError) Text("Не похоже на ссылку или ID видео") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = ui.playback, onCheckedChange = vm::setPlayback)
                    Text("Проигрывать 5 секунд (тихо)")
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = vm::start, enabled = !ui.running) { Text("Проверить") }
                    if (ui.running) OutlinedButton(onClick = vm::stop) { Text("Стоп") }
                    OutlinedButton(
                        enabled = ui.reports.isNotEmpty(),
                        onClick = {
                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("Lyra · отчёт", vm.reportText()))
                            Toast.makeText(ctx, "Отчёт скопирован", Toast.LENGTH_SHORT).show()
                        },
                    ) { Text("Скопировать отчёт") }
                }
            }
            if (ui.running) item {
                Column {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(ui.progress, style = MaterialTheme.typography.bodySmall)
                }
            } else if (ui.progress.isNotEmpty()) item { Text(ui.progress, style = MaterialTheme.typography.bodySmall) }
            if (ui.reports.isNotEmpty()) {
                item {
                    Text(DiagnosticsReport.summary(ui.reports), style = MaterialTheme.typography.titleMedium)
                }
                item {
                    Text(
                        DiagnosticsReport.table(ui.reports),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                    )
                    Text("✓ работает   ~ URL есть, но Range отклонён   ✗ ошибка", style = MaterialTheme.typography.bodySmall)
                }
                items(ui.reports) { r ->
                    HorizontalDivider()
                    Text("${ui.reports.indexOf(r) + 1}. ${r.track.title}", style = MaterialTheme.typography.titleSmall)
                    Text(
                        buildString {
                            appendLine(if (r.resolvedClient != null) "поток: ${r.resolvedClient}, itag ${r.resolvedItag}, ${r.resolveMs ?: 0} мс" else "поток: нет (${r.resolveError ?: "?"})")
                            r.altVideoId?.let { appendLine("заблокирован → альтернатива $it") }
                            r.chunks?.let { appendLine("2 чанка: ${if (it.ok) "OK" else "ОШИБКА"} ${it.detail}") }
                            r.playback?.let { appendLine("5 секунд: ${if (it.ok) "OK" else "ОШИБКА"} ${it.detail}${it.firstSoundMs?.let { t -> ", звук через $t мс" } ?: ""}") }
                        }.trim(),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

/** Раздел «Волна»: что дали источники кандидатов при последнем пополнении, ошибки, доли слотов, последние треки и откуда они. */
@Composable
private fun WaveDiagCard(w: com.volna.music.wave.WaveDiagSnapshot, onCopy: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Волна", style = MaterialTheme.typography.titleSmall)
            if (w.refillCount == 0) Text("Пополнений ещё не было (запустите «Мою волну»)", style = MaterialTheme.typography.bodySmall)
            else {
                Text("Пополнений: ${w.refillCount}, пул: ${w.poolSize} (лайкнутых ${w.poolLiked})", style = MaterialTheme.typography.bodySmall)
                val lines = w.sources.joinToString("\n") { st ->
                    val r = if (st.count >= 0) "${st.count}" else "ошибка"
                    "%-22s %-7s %d мс".format(st.name.take(22), r, st.ms) + (st.error?.let { " — $it" } ?: "")
                }
                Text(lines, fontFamily = FontFamily.Monospace, fontSize = 11.sp, modifier = Modifier.horizontalScroll(rememberScrollState()))
            }
            val sl = w.slots
            if (sl.total > 0) {
                fun pct(n: Int) = "${n * 100 / sl.total}%"
                Text("Слоты сессии (${sl.total}): знакомое ${pct(sl.familiar)}, смежное ${pct(sl.adjacent)}, новое ${pct(sl.novel)}, прочее ${pct(sl.other)}; из лайков ${pct(sl.liked)}", style = MaterialTheme.typography.bodySmall)
            }
            if (w.errors.isNotEmpty()) {
                Text("Последние ошибки:", style = MaterialTheme.typography.labelMedium)
                Text(w.errors.joinToString("\n"), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }
            if (w.served.isNotEmpty()) {
                Text("Последние треки: откуда взяты и чем кончились", style = MaterialTheme.typography.labelMedium)
                Text(w.served.asReversed().joinToString("\n") { it.line() }, fontFamily = FontFamily.Monospace, fontSize = 11.sp, modifier = Modifier.horizontalScroll(rememberScrollState()))
            }
            if (w.served.isNotEmpty() || w.refillCount > 0) OutlinedButton(onClick = onCopy) { Text("Скопировать отчёт о волне") }
        }
    }
}
