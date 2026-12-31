package com.volna.music.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.sp
import com.volna.music.ui.components.title
import com.volna.music.ui.components.hint
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.volna.music.BuildConfig
import com.volna.music.data.stats.StatsExportFormat
import com.volna.music.desktop.AppPaths
import com.volna.music.desktop.audio.OutputDevice
import com.volna.music.desktop.di.DesktopPrefs
import com.volna.music.domain.AuthState
import com.volna.music.domain.ThemeMode
import com.volna.music.ui.components.ScreenTitle
import com.volna.music.ui.screens.settings.SettingsViewModel
import com.volna.music.ui.screens.stats.StatsSettingsViewModel
import com.volna.music.ui.screens.stats.shareExportFile
import com.volna.music.ui.navigation.LocalNavigator
import com.volna.music.ui.navigation.Route

private val ThemeMode.label: String
    get() = when (this) { ThemeMode.DARK, ThemeMode.BLACK -> "Чёрная"; ThemeMode.AURA -> "Аура"; ThemeMode.LIGHT -> "Светлая"; ThemeMode.SYSTEM -> "Как в системе" }

/** Настройки Lyra для Windows: аккаунт, воспроизведение, звук, внешний вид, данные и сведения о программе. */
@Composable
fun DesktopSettingsScreen() {
    val container = LocalDesktopContainer.current
    val vm: SettingsViewModel = hiltViewModel()
    val statsVm: StatsSettingsViewModel = hiltViewModel()
    val ui by vm.ui.collectAsStateWithLifecycle()
    val checking by container.auth.sessionChecking.collectAsStateWithLifecycle()
    val s = ui.settings
    val nav = LocalNavigator.current
    var dialog by remember { mutableStateOf<String?>(null) }
    val prefs = remember { DesktopPrefs(container.context) }
    var normalize by remember { mutableStateOf(prefs.normalize) }
    var outputs by remember { mutableStateOf<List<OutputDevice>>(emptyList()) }
    var output by remember { mutableStateOf(prefs.output) }
    androidx.compose.runtime.LaunchedEffect(Unit) { outputs = runCatching { container.audio.outputs() }.getOrDefault(emptyList()) }

    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp)) {
            com.volna.music.ui.season.SeasonGarland()
            Text("Настройки", style = MaterialTheme.typography.displaySmall.copy(fontSize = 32.sp, lineHeight = 38.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.ExtraBold), modifier = Modifier.padding(top = 4.dp, bottom = 4.dp))
            Group("Аккаунт") {
                when (val a = ui.auth) {
                    is AuthState.LoggedIn -> {
                        val kept = remember(a) { container.sessionKeeper.hasProfile() }
                        val note = "Lyra хранит отдельный профиль браузера, чтобы вход держался. «Выйти» его удаляет".takeIf { kept }
                        Row2("Вы вошли как ${a.account.name}", listOfNotNull(a.account.email, note).joinToString("\n").ifEmpty { null }) {
                            OutlinedButton(onClick = { dialog = "logout" }) { Text("Выйти") }
                        }
                    }
                    AuthState.Guest -> if (checking) Row2("Проверяю вход…", "Это может занять до полутора минут") {} else Row2(
                        if (ui.sessionExpired) "Сеанс истёк" else "Вы гость",
                        if (ui.sessionExpired) "Войдите заново, чтобы вернуть рекомендации и библиотеку" else "Войдите, чтобы слушать рекомендации, лайки и плейлисты",
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            // мёртвый вход лежит в файле и проверяется при каждом запуске — даём от него избавиться
                            if (ui.sessionExpired) OutlinedButton(onClick = { vm.logout() }) { Text("Забыть вход") }
                            Button(onClick = { nav.push(Route.Login) }) { Text(if (ui.sessionExpired) "Войти снова" else "Войти") }
                        }
                    }
                }
                Divider()
                Switch2("Отправлять историю прослушиваний в YouTube", "Прослушанное попадёт в историю вашего аккаунта", s.sendHistoryToYoutube) { v -> vm.update { it.copy(sendHistoryToYoutube = v) } }
            }
            Group("Воспроизведение") {
                Row2("Плавный переход между треками", if (s.crossfadeSeconds == 0) "Выключен" else "${s.crossfadeSeconds} с") {
                    OutlinedButton(onClick = { dialog = "crossfade" }) { Text("Изменить") }
                }
                Divider()
                Switch2("Не смешивать треки одного альбома", "Умный режим: соседние треки альбома играют без наложения", s.crossfadeSkipSameAlbum) { v -> vm.update { it.copy(crossfadeSkipSameAlbum = v) } }
                Divider()
                Row2("Качество потока", s.streamQualityWifi.title) {
                    OutlinedButton(onClick = { dialog = "quality" }) { Text("Изменить") }
                }
            }
            Group("Звук") {
                Switch2("Одинаковая громкость", "Громкие треки приглушаются до общего уровня", normalize) { v -> normalize = v; prefs.normalize = v; container.audio.setNormalization(v) }
                Divider()
                Row2("Устройство вывода", outputs.firstOrNull { it.id == output }?.name ?: "Как в Windows (по умолчанию)") {
                    OutlinedButton(onClick = { dialog = "output" }) { Text("Выбрать") }
                }
            }
            Group("Окно") {
                var tray by remember { mutableStateOf(prefs.closeToTray) }
                Switch2("Закрывать в трей", "Крестик сворачивает Lyra в область уведомлений, музыка продолжает играть", tray) { v -> tray = v; prefs.closeToTray = v; DesktopShortcuts.closeToTray = v }
                if (container.autostart.supported) {
                    Divider()
                    var autostart by remember { mutableStateOf(container.autostart.isEnabled()) }
                    val blocked = remember(autostart) { autostart && container.autostart.disabledByWindows() }
                    Switch2(
                        "Запускать вместе с Windows",
                        if (blocked) "Отключено в диспетчере задач, на вкладке «Автозагрузка»: включите там, иначе Windows не запустит Lyra"
                        else "При входе в Windows Lyra запускается свёрнутой в область уведомлений, без окна",
                        autostart,
                    ) { v -> if (container.autostart.set(v)) autostart = v }
                }
            }
            Group("Minecraft") {
                var remote by remember { mutableStateOf(prefs.minecraftRemote) }
                Switch2("Управление из Minecraft", "Мод Hvoya Lyra на этом компьютере показывает, что играет, и управляет музыкой", remote) { v ->
                    remote = v; prefs.minecraftRemote = v; container.remote.setEnabled(v)
                }
            }
            Group("Статистика") {
                Switch2("Определять жанры", com.volna.music.ui.season.GENRE_NOTE, s.genreConsent == com.volna.music.domain.GenreConsent.YES) { v ->
                    vm.update { com.volna.music.ui.season.answerGenres(it, v) }
                }
            }
            Group("Внешний вид") {
                Row2("Тема", s.theme.label) { OutlinedButton(onClick = { dialog = "theme" }) { Text("Изменить") } }
                if (com.volna.music.ui.season.newYearSwitchVisible(s, com.volna.music.ui.season.SeasonClock.today())) {
                    Divider()
                    Switch2("Новогоднее оформление", "Праздничные цвета, снег и гирлянда поверх темы", s.newYear) { v -> vm.update { it.copy(newYear = v) } }
                }
                Divider()
                val clip by container.clips.enabled.collectAsStateWithLifecycle()
                Switch2("Клип на фоне", "Видео без звука, около 15–30 МБ на песню. На лимитном подключении не показывается" + if (LowPower.enabled) ". Сейчас не показывается: включена меньшая нагрузка" else "", clip) { v ->
                    prefs.clipBackground = v; container.clips.setEnabled(v)
                }
                // запоминаем на время показа экрана: иначе после «Включить снова» строка исчезает вместе с новым пояснением
                val showSafe = remember { com.volna.music.desktop.RenderMode.safeMode }
                if (showSafe) {
                    var reset by remember { mutableStateOf(false) }
                    val probeFailed = remember { com.volna.music.desktop.RenderMode.probeFailed }
                    val hint = when {
                        probeFailed && reset -> "Lyra проверит графику при следующем запуске. Если проверка пройдёт, размытие и фон включатся ещё через один запуск"
                        probeFailed -> "Проверка графики не пройдена. Можно проверить ещё раз."
                        reset -> "Размытие и анимированный фон включатся при следующем запуске"
                        else -> "Прошлый запуск закончился сбоем в графике. Можно попробовать снова."
                    }
                    Divider()
                    Row2("Эффекты выключены", hint) {
                        OutlinedButton(enabled = !reset, onClick = { com.volna.music.desktop.RenderMode.resetSafeMode(); reset = true }) { Text("Включить снова") }
                    }
                }
            }
            Group("Производительность") {
                val mode = LowPower.mode
                val note = when {
                    mode != LowPowerMode.AUTO -> mode.title
                    LowPower.enabled -> "Автоматически: сейчас включено, компьютер слабый"
                    else -> "Автоматически: сейчас выключено"
                }
                Row2("Меньше нагрузки на компьютер", "$note. Фон стоит неподвижно, анимации идут реже") {
                    OutlinedButton(onClick = { dialog = "lowPower" }) { Text("Изменить") }
                }
            }
            Group("Данные") {
                Row2("«Моя волна»", "Сбросить всё, что Lyra узнала о ваших вкусах") { OutlinedButton(onClick = { dialog = "resetWave" }) { Text("Сбросить") } }
                Divider()
                var copied by remember { mutableStateOf(false) }
                Row2("Отчёт о волне", if (copied) "Скопировано в буфер обмена" else "Сведения о работе «Моей волны» без личных данных, чтобы приложить к сообщению об ошибке") {
                    OutlinedButton(onClick = {
                        runCatching {
                            java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(container.waveReportText()), null)
                            copied = true
                        }
                    }) { Text("Скопировать отчёт о волне") }
                }
                Divider()
                Row2("Статистика прослушиваний", "Хранится только на этом компьютере") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { dialog = "exportStats" }) { Text("Экспорт") }
                        OutlinedButton(onClick = { dialog = "resetStats" }) { Text("Сбросить") }
                    }
                }
            }
            Group("Программа") {
                val openTour = com.volna.music.ui.screens.onboarding.LocalOpenTour.current
                Row2("Как пользоваться Lyra", "Короткое знакомство с возможностями") { OutlinedButton(onClick = openTour) { Text("Открыть") } }
                Divider()
                Row2("Lyra для Windows ${BuildConfig.VERSION_NAME}", "Основана на Android-приложении Lyra, лицензия GPL-3.0") {}
                Divider()
                Row2("Журнал работы", "Ошибки входа, поиска потоков и воспроизведения. Пароли, cookie и ссылки в него не попадают.") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { nav.push(Route.Diagnostics) }) { Text("Показать") }
                        OutlinedButton(onClick = { openLogsFolder() }) { Text("Открыть папку") }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    when (dialog) {
        "lowPower" -> Choice("Меньше нагрузки на компьютер", LowPowerMode.entries.map { it to it.title }, LowPower.mode, {
            LowPower.mode = it; prefs.lowPower = it.key; dialog = null
        }) { dialog = null }
        "logout" -> Confirm("Выйти из аккаунта?", "Lyra забудет сохранённый вход на этом компьютере и удалит свой профиль браузера.", "Выйти", { vm.logout(); dialog = null }) { dialog = null }
        "resetWave" -> Confirm("Сбросить «Мою волну»?", "Профиль вкусов будет очищен, волна начнёт знакомство заново.", "Сбросить", { vm.resetWave(); dialog = null }) { dialog = null }
        "resetStats" -> Confirm("Сбросить статистику?", "История прослушиваний будет удалена с этого компьютера.", "Сбросить", { statsVm.reset(); dialog = null }) { dialog = null }
        "exportStats" -> Choice("Экспорт статистики", listOf(StatsExportFormat.CSV to "Таблица CSV", StatsExportFormat.JSON to "JSON"), null, {
            statsVm.export(it) { file, mime -> shareExportFile(container.context, file, mime) }; dialog = null
        }) { dialog = null }
        "theme" -> Choice("Тема", listOf(ThemeMode.AURA to "Аура", ThemeMode.BLACK to "Чёрная", ThemeMode.LIGHT to "Светлая", ThemeMode.SYSTEM to "Как в системе"), s.theme, {
            vm.update { a -> a.copy(theme = it) }; dialog = null
        }) { dialog = null }
        "crossfade" -> Choice("Плавный переход", listOf(0, 2, 4, 6, 8, 12).map { it to if (it == 0) "Выключен" else "$it с" }, s.crossfadeSeconds, {
            vm.update { a -> a.copy(crossfadeSeconds = it) }; dialog = null
        }) { dialog = null }
        "quality" -> Choice(
            "Качество потока", com.volna.music.domain.model.AudioQuality.entries.map { it to "${it.title} — ${it.hint}" }, s.streamQualityWifi,
            { q -> vm.update { a -> a.copy(streamQualityWifi = q, streamQualityMobile = q) }; dialog = null },
        ) { dialog = null }
        "output" -> Choice("Устройство вывода", listOf<Pair<String?, String>>(null to "Как в Windows (по умолчанию)") + outputs.map { it.id to it.name }, output, {
            output = it; prefs.output = it; container.audio.selectOutput(it); container.player.refreshOutputs(); dialog = null
        }) { dialog = null }
    }
}

fun openLogsFolder() {
    runCatching {
        val dir = AppPaths.logsDir
        if (System.getProperty("os.name").lowercase().contains("win")) ProcessBuilder("explorer.exe", dir.absolutePath).start()
        else java.awt.Desktop.getDesktop().open(dir)
    }
}

@Composable
private fun Group(title: String, content: @Composable () -> Unit) {
    Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 20.dp, bottom = 8.dp))
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Color.White.copy(alpha = 0.06f)).padding(horizontal = 16.dp, vertical = 6.dp)) { content() }
}


@Composable private fun Divider() = HorizontalDivider(color = Color.White.copy(alpha = 0.08f))

@Composable
private fun Row2(title: String, subtitle: String?, trailing: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailing()
    }
}

@Composable
private fun Switch2(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) =
    Row2(title, subtitle) { Switch(checked, onChange) }

@Composable
private fun Confirm(title: String, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) }, text = { Text(text) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
private fun <T> Choice(title: String, options: List<Pair<T, String>>, selected: T?, onSelect: (T) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                options.forEach { (v, label) ->
                    Row(Modifier.fillMaxWidth().selectable(v == selected, onClick = { onSelect(v) }).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(v == selected, onClick = null)
                        Text(label, Modifier.padding(start = 12.dp))
                    }
                }
            }
        },
        confirmButton = {}, dismissButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
    )
}
