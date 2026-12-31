package com.volna.music.ui.screens.settings

import com.volna.music.domain.GenreConsent
import com.volna.music.ui.components.faintLine
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.volna.music.BuildConfig
import com.volna.music.domain.model.Account
import com.volna.music.domain.AppSettings
import com.volna.music.domain.AuthState
import com.volna.music.domain.ClipMode
import com.volna.music.domain.ThemeMode
import com.volna.music.domain.model.AudioQuality
import com.volna.music.ui.components.Cover
import com.volna.music.ui.components.LocalChromeBottomPadding
import com.volna.music.ui.components.ScreenTitle
import com.volna.music.ui.components.glass
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.volna.music.ui.components.LocalReselectTick
import com.volna.music.ui.components.formatBytes
import com.volna.music.ui.components.title
import com.volna.music.ui.navigation.CollectionTab
import com.volna.music.ui.navigation.LocalNavigator
import com.volna.music.ui.navigation.Route
import com.volna.music.ui.navigation.Tab
import com.volna.music.ui.navigation.ActionsViewModel

@Composable
fun SettingsScreen(vm: SettingsViewModel = hiltViewModel(), actions: ActionsViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val statsVm = hiltViewModel<com.volna.music.ui.screens.stats.StatsSettingsViewModel>()
    val context = androidx.compose.ui.platform.LocalContext.current
    SettingsContent(
        ui = ui,
        onUpdate = vm::update,
        onLogin = { nav.push(Route.Login) },
        onLogout = vm::logout,
        onSwitchAccount = vm::loadAccounts,
        onPickAccount = vm::selectAccount,
        onDismissAccounts = vm::dismissAccounts,
        onResetWave = vm::resetWave,
        onManageDownloads = { actions.coordinator.requestCollection(CollectionTab.Downloads); nav.selectTab(Tab.Collection) },
        onStorage = { nav.push(Route.Storage) },
        onDiagnostics = { nav.push(Route.Diagnostics) },
        onResetStats = statsVm::reset,
        onExportStats = { format -> statsVm.export(format) { file, mime -> com.volna.music.ui.screens.stats.shareExportFile(context, file, mime) } },
    )
}

private val ThemeMode.label: String
    get() = when (this) { ThemeMode.DARK, ThemeMode.BLACK -> "Чёрная"; ThemeMode.AURA -> "Аура"; ThemeMode.LIGHT -> "Светлая"; ThemeMode.SYSTEM -> "Как в системе" }

private val ClipMode.label: String
    get() = when (this) { ClipMode.ALWAYS -> "Всегда"; ClipMode.WIFI_ONLY -> "Только по Wi-Fi"; ClipMode.OFF -> "Выключено" }

private enum class Dlg { StreamWifi, StreamMobile, Clip, Download, Theme, ResetWave, ResetStats, ExportStats, Logout }

@Composable
fun SettingsContent(
    ui: SettingsUi,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    onLogin: () -> Unit,
    onLogout: () -> Unit,
    onSwitchAccount: () -> Unit,
    onPickAccount: (Account) -> Unit,
    onDismissAccounts: () -> Unit,
    onResetWave: () -> Unit,
    onManageDownloads: () -> Unit,
    onDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
    onStorage: () -> Unit = {},
    onResetStats: () -> Unit = {},
    onExportStats: (com.volna.music.data.stats.StatsExportFormat) -> Unit = {},
) {
    val s = ui.settings
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottom = LocalChromeBottomPadding.current
    val listState = rememberLazyListState()
    val tick = LocalReselectTick.current
    LaunchedEffect(tick) { if (tick > 0) listState.animateScrollToItem(0) }
    var dialog by remember { mutableStateOf<Dlg?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val notificationsEnabled by com.volna.music.ui.components.rememberNotificationsEnabled()

    LazyColumn(modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(top = top, bottom = bottom + 24.dp)) {
        item { ScreenTitle("Настройки") }
        item { AccountCard(ui.auth, ui.sessionExpired, onLogin, onSwitchAccount, { dialog = Dlg.Logout }, onForget = onLogout) }

        if (!notificationsEnabled) item {
            SettingsGroup("Уведомления") {
                ValueRow("Уведомления выключены", "Включить") { com.volna.music.ui.components.openNotificationSettings(context) }
            }
        }

        item {
            SettingsGroup("Воспроизведение") {
                ValueRow("Качество по Wi-Fi", s.streamQualityWifi.title) { dialog = Dlg.StreamWifi }
                RowDivider()
                ValueRow("Качество по мобильной сети", s.streamQualityMobile.title) { dialog = Dlg.StreamMobile }
                RowDivider()
                ValueRow("Клип на фоне", s.clipMode.label) { dialog = Dlg.Clip }
                RowDivider()
                CrossfadeRow(s.crossfadeSeconds) { v -> onUpdate { a -> a.copy(crossfadeSeconds = v) } }
                if (s.crossfadeSeconds > 0) {
                    RowDivider()
                    SwitchRow("Не смешивать треки одного альбома", "Альбомные треки, переходящие друг в друга, играют без наложения", s.crossfadeSkipSameAlbum) {
                        onUpdate { a -> a.copy(crossfadeSkipSameAlbum = it) }
                    }
                }
                RowDivider()
                SwitchRow("Экономия трафика на мобильной сети", "Буфер вперёд не больше 15 секунд, следующий трек почти не подгружается заранее", s.dataSaverMobile) {
                    onUpdate { a -> a.copy(dataSaverMobile = it) }
                }
                RowDivider()
                SwitchRow("Отправлять прослушивания в историю YouTube", "Рекомендации YouTube Music будут учитывать то, что вы слушаете здесь", s.sendHistoryToYoutube) {
                    onUpdate { a -> a.copy(sendHistoryToYoutube = it) }
                }
            }
        }
        item {
            SettingsGroup("Загрузки") {
                ValueRow("Качество скачивания", s.downloadQuality?.title ?: "Спрашивать каждый раз") { dialog = Dlg.Download }
                RowDivider()
                SwitchRow("Только по Wi-Fi", null, s.downloadWifiOnly) { onUpdate { a -> a.copy(downloadWifiOnly = it) } }
                RowDivider()
                SwitchRow("Автоскачивание «Мне нравится»", "Новые лайки будут скачиваться сами", s.autoDownloadLiked) { onUpdate { a -> a.copy(autoDownloadLiked = it) } }
                RowDivider()
                com.volna.music.ui.screens.storage.StorageEntryRow(ui.usedBytes, onStorage)
            }
        }
        item {
            SettingsGroup("Внешний вид") {
                ValueRow("Тема", s.theme.label) { dialog = Dlg.Theme }
                if (com.volna.music.ui.season.newYearSwitchVisible(s, com.volna.music.ui.season.SeasonClock.today())) {
                    RowDivider()
                    SwitchRow("Новогоднее оформление", "Праздничные цвета, снег и гирлянда поверх темы", s.newYear) { onUpdate { a -> a.copy(newYear = it) } }
                }
            }
        }
        item {
            SettingsGroup("Статистика") {
                SwitchRow("Определять жанры", com.volna.music.ui.season.GENRE_NOTE, s.genreConsent == GenreConsent.YES) {
                    onUpdate { a -> com.volna.music.ui.season.answerGenres(a, it) }
                }
            }
        }
        item {
            SettingsGroup("Волна") { ValueRow("Сбросить статистику волны", "Лайки, пропуски и вкусы будут забыты") { dialog = Dlg.ResetWave } }
        }
        item {
            SettingsGroup("О приложении") {
                ValueRow("Как пользоваться Lyra", null, com.volna.music.ui.screens.onboarding.LocalOpenTour.current)
                RowDivider()
                ValueRow("Проверка воспроизведения", "Диагностика получения аудиопотоков", onDiagnostics)
                RowDivider()
                ValueRow("Версия", BuildConfig.VERSION_NAME, null)
            }
        }
        item {
            SettingsGroup("Статистика") {
                ValueRow("Экспорт статистики", "CSV или JSON, через «Поделиться»") { dialog = Dlg.ExportStats }
                RowDivider()
                ValueRow("Сбросить статистику", "Удалит всю историю прослушиваний на этом телефоне") { dialog = Dlg.ResetStats }
            }
        }
        item {
            Text(
                "Шрифт Manrope — SIL Open Font License 1.1. «Lyra» — неофициальный клиент YouTube Music.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
            )
        }
    }

    when (dialog) {
        Dlg.StreamWifi -> ChoiceDialog("Качество по Wi-Fi", AudioQuality.entries.map { it to it.title }, s.streamQualityWifi, { onUpdate { a -> a.copy(streamQualityWifi = it) } }) { dialog = null }
        Dlg.StreamMobile -> ChoiceDialog("Качество по мобильной сети", AudioQuality.entries.map { it to it.title }, s.streamQualityMobile, { onUpdate { a -> a.copy(streamQualityMobile = it) } }) { dialog = null }
        Dlg.Clip -> ChoiceDialog("Клип на фоне", ClipMode.entries.map { it to it.label }, s.clipMode, { onUpdate { a -> a.copy(clipMode = it) } }) { dialog = null }
        Dlg.Download -> ChoiceDialog(
            "Качество скачивания",
            AudioQuality.entries.map { it as AudioQuality? to it.title } + (null to "Спрашивать каждый раз"),
            s.downloadQuality, { onUpdate { a -> a.copy(downloadQuality = it) } },
        ) { dialog = null }
        Dlg.Theme -> ChoiceDialog("Тема", listOf(ThemeMode.BLACK, ThemeMode.AURA, ThemeMode.LIGHT, ThemeMode.SYSTEM).map { it to it.label }, if (s.theme == ThemeMode.DARK) ThemeMode.BLACK else s.theme, { onUpdate { a -> a.copy(theme = it) } }) { dialog = null }
        Dlg.ResetWave -> ConfirmDialog("Сбросить статистику волны?", "Волна забудет ваши лайки, дизлайки и пропуски и начнёт подбирать музыку заново.", "Сбросить", { onResetWave(); dialog = null }) { dialog = null }
        Dlg.ResetStats -> ConfirmDialog("Сбросить статистику?", "Вся история прослушиваний, итоги и счётчики «Моей волны» на этом телефоне будут удалены без возможности восстановления. Вкусы волны это не затронет.", "Сбросить", { onResetStats(); dialog = null }) { dialog = null }
        Dlg.ExportStats -> ChoiceDialog(
            "Экспорт статистики", com.volna.music.data.stats.StatsExportFormat.entries.map { it to (if (it == com.volna.music.data.stats.StatsExportFormat.CSV) "CSV (таблица)" else "JSON (все данные)") },
            null, { onExportStats(it) },
        ) { dialog = null }
        Dlg.Logout -> ConfirmDialog("Выйти из аккаунта?", "Лайки, плейлисты и история станут недоступны, пока вы снова не войдёте.", "Выйти", { onLogout(); dialog = null }) { dialog = null }
        null -> Unit
    }
    ui.accounts?.let { list ->
        val current = (ui.auth as? AuthState.LoggedIn)?.account
        ChoiceDialog("Сменить аккаунт", list.map { it to (it.name + (it.handle?.let { h -> " · $h" } ?: "")) }, list.firstOrNull { it.pageId == current?.pageId && it.name == current?.name }, onPickAccount, onDismissAccounts)
    }
}

@Composable
private fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.padding(top = 24.dp)) {
        Text(
            title.uppercase(), style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 28.dp, end = 16.dp, bottom = 10.dp),
        )
        val shape = RoundedCornerShape(28.dp)
        Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(shape).glass(shape, density = 0.45f), content = content)
    }
}

@Composable
private fun RowDivider() {
    Box(Modifier.padding(horizontal = 20.dp).fillMaxWidth().height(1.dp).background(faintLine(0.08f)))
}

@Composable
private fun ValueRow(title: String, value: String?, onClick: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .heightIn(min = 60.dp).padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (value != null) Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (onClick != null) Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun CrossfadeRow(seconds: Int, onChange: (Int) -> Unit) {
    var drag by remember(seconds) { mutableStateOf(seconds.toFloat()) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Плавный переход", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Text(if (drag.toInt() == 0) "Выкл" else "${drag.toInt()} с", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        androidx.compose.material3.Slider(
            value = drag, onValueChange = { drag = it }, valueRange = 0f..12f, steps = 11,
            onValueChangeFinished = { onChange(drag.toInt()) },
        )
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = 60.dp).padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked, onCheckedChange = null)
    }
}

@Composable
private fun AccountCard(auth: AuthState, sessionExpired: Boolean, onLogin: () -> Unit, onSwitch: () -> Unit, onLogout: () -> Unit, onForget: () -> Unit) {
    Column(
        Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(32.dp))
            .glass(RoundedCornerShape(32.dp), density = 0.45f).padding(20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val account = (auth as? AuthState.LoggedIn)?.account
            Cover(account?.avatarUrl, account?.name ?: "guest", Modifier.size(72.dp), CircleShape)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(account?.name ?: "Гость", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    account?.email ?: account?.handle
                        ?: if (sessionExpired) "Сессия Google истекла — войдите снова" else "Войдите, чтобы видеть лайки, плейлисты и историю",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        if (auth is AuthState.LoggedIn) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onSwitch, Modifier.weight(1f)) { Text("Сменить аккаунт", maxLines = 1) }
                OutlinedButton(onClick = onLogout, Modifier.weight(1f)) { Text("Выйти") }
            }
        } else {
            Button(onClick = onLogin, Modifier.fillMaxWidth().height(52.dp)) { Text(if (sessionExpired) "Войти снова" else "Войти через YouTube") }
            if (sessionExpired) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onForget, Modifier.fillMaxWidth()) { Text("Забыть вход") }
            }
        }
    }
}

@Composable
fun <T> ChoiceDialog(title: String, options: List<Pair<T, String>>, selected: T?, onSelect: (T) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                options.forEach { (value, label) ->
                    Row(
                        Modifier.fillMaxWidth().selectable(value == selected, role = Role.RadioButton) { onSelect(value); onDismiss() }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(value == selected, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
private fun ConfirmDialog(title: String, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) }, text = { Text(text) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm, color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}
