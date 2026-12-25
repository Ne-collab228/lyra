package com.volna.music.ui.screens.storage

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.volna.music.data.storage.StorageCategory
import com.volna.music.data.storage.StorageVolume
import com.volna.music.domain.model.AudioQuality
import com.volna.music.ui.components.BackButton
import com.volna.music.ui.components.LocalChromeBottomPadding
import com.volna.music.ui.components.SkeletonBox
import com.volna.music.ui.components.cascadeIn
import com.volna.music.ui.components.formatBytes
import com.volna.music.ui.components.glass
import com.volna.music.ui.components.title
import com.volna.music.ui.components.tracksCountText
import com.volna.music.ui.navigation.LocalNavigator
import com.volna.music.ui.navigation.Route
import com.volna.music.ui.screens.settings.ChoiceDialog
import java.io.File

@Composable
fun StorageScreen(vm: StorageViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    StorageContent(
        ui = ui,
        onBack = { nav.back() },
        onOpenDownloads = { nav.push(Route.StorageDownloads) },
        onClear = vm::clear,
        onStreamLimit = vm::setStreamLimit,
        onDownloadLimit = vm::setDownloadLimit,
        onSetLocation = vm::setLocation,
    )
}

private sealed interface Ask {
    data class Clear(val category: StorageCategory) : Ask
    data object ClearDownloads : Ask
    data object StreamLimit : Ask
    data object DownloadLimit : Ask
    data object Location : Ask
    data class Move(val volume: StorageVolume) : Ask
}

@Composable
fun StorageContent(
    ui: StorageUi,
    onBack: () -> Unit,
    onOpenDownloads: () -> Unit,
    onClear: (StorageCategory) -> Unit,
    onStreamLimit: (Long) -> Unit,
    onDownloadLimit: (Int) -> Unit,
    onSetLocation: (StorageVolume, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottom = LocalChromeBottomPadding.current
    var ask by remember { mutableStateOf<Ask?>(null) }
    val b = ui.breakdown

    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(top = top, bottom = bottom + 24.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                BackButton(onBack)
                Spacer(Modifier.width(12.dp))
                Text("Память", style = MaterialTheme.typography.displaySmall.copy(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.ExtraBold))
            }
        }
        item { Hero(ui, Modifier.padding(horizontal = 16.dp).cascadeIn("storage_hero", 0)) }

        ui.move?.let { m -> item { MoveCard(m, Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp)) } }

        val order = listOf(StorageCategory.DOWNLOADS, StorageCategory.STREAM, StorageCategory.IMAGES, StorageCategory.APP_DATA, StorageCategory.OTHER)
        order.forEachIndexed { i, c ->
            item(key = c.name) {
                CategoryCard(c, ui, b?.of(c), onOpenDownloads, { ask = it }, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp).cascadeIn("storage_${c.name}", i + 1))
            }
        }

        item { SectionLabel("Лимиты и место") }
        item {
            Group(Modifier.cascadeIn("storage_limits", 6)) {
                ValueLine("Кэш стриминга", "${streamLimitLabel(ui.streamLimitBytes)} · применяется сразу") { ask = Ask.StreamLimit }
                Divider()
                ValueLine("Лимит скачанного", downloadLimitLabel(ui.downloadLimitMb)) { ask = Ask.DownloadLimit }
                Divider()
                val here = ui.volumes.firstOrNull { it.root == ui.downloadRoot } ?: ui.volumes.firstOrNull()
                ValueLine("Хранить скачанное", here?.label ?: "Внутренняя память") { ask = Ask.Location }
            }
        }
        item {
            Text(
                "Кэш стриминга — то, что вы недавно слушали по сети: так треки быстрее запускаются и не тратят трафик повторно. Система тоже может его очистить.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 28.dp, vertical = 14.dp),
            )
        }
    }

    when (val a = ask) {
        is Ask.Clear -> ConfirmDialog(
            "Очистить «${a.category.title}»?",
            when (a.category) {
                StorageCategory.STREAM -> "Недавно прослушанное по сети придётся загружать заново. Скачанные треки не затрагиваются."
                StorageCategory.IMAGES -> "Обложки и картинки загрузятся заново, когда понадобятся."
                StorageCategory.APP_DATA -> "Будет сброшена статистика волны: лайки, пропуски и вкусы забудутся. Скачанные треки и настройки останутся."
                else -> "Временные файлы приложения будут удалены."
            },
            if (a.category == StorageCategory.APP_DATA) "Сбросить" else "Очистить",
            { onClear(a.category); ask = null }, { ask = null },
        )
        Ask.ClearDownloads -> ConfirmDialog(
            "Удалить все скачанные треки?",
            "${tracksCountText(ui.downloads.size)}, ${formatBytes(ui.downloadBytes)}. Офлайн они перестанут играть, их придётся скачать заново.",
            "Удалить всё", { onClear(StorageCategory.DOWNLOADS); ask = null }, { ask = null },
        )
        Ask.StreamLimit -> ChoiceDialog("Кэш стриминга", streamLimitOptions, ui.streamLimitBytes, onStreamLimit) { ask = null }
        Ask.DownloadLimit -> ChoiceDialog("Лимит скачанного", downloadLimitOptions.map { it to downloadLimitLabel(it) }, ui.downloadLimitMb, onDownloadLimit) { ask = null }
        Ask.Location -> VolumeDialog(ui, { v -> ask = if (v.root == ui.downloadRoot) null else Ask.Move(v) }) { ask = null }
        is Ask.Move -> MoveDialog(ui, a.volume, { move -> onSetLocation(a.volume, move); ask = null }) { ask = null }
        null -> Unit
    }
}

@Composable
private fun Hero(ui: StorageUi, modifier: Modifier = Modifier) {
    val b = ui.breakdown
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(32.dp)).glass(RoundedCornerShape(32.dp), density = 0.45f).padding(20.dp)) {
        if (b == null) {
            SkeletonBox(Modifier.width(150.dp).height(36.dp))
            Spacer(Modifier.height(16.dp))
            SkeletonBox(Modifier.fillMaxWidth().height(16.dp), RoundedCornerShape(8.dp))
            Spacer(Modifier.height(16.dp))
            SkeletonBox(Modifier.fillMaxWidth(0.7f).height(14.dp))
            return@Column
        }
        Text("Занято приложением", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        AnimatedBytesText(b.appBytes, style = MaterialTheme.typography.displaySmall.copy(fontSize = 38.sp, lineHeight = 44.sp, fontWeight = FontWeight.ExtraBold))
        Spacer(Modifier.height(16.dp))
        UsageBar(StorageCategory.entries.map { it.color to b.of(it) })
        Spacer(Modifier.height(14.dp))
        // Легенда: две колонки, чтобы пять категорий не растягивали карточку.
        val cats = StorageCategory.entries
        cats.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                pair.forEach { c ->
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        LegendDot(c.color)
                        Spacer(Modifier.width(8.dp))
                        Text(shortTitle(c), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        Spacer(Modifier.width(6.dp))
                        Text(formatBytes(b.of(c)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        Spacer(Modifier.height(16.dp))
        val used = (b.totalBytes - b.freeBytes).coerceAtLeast(0)
        Row(Modifier.fillMaxWidth()) {
            Text("Свободно на устройстве", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            AnimatedBytesText(b.freeBytes, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
            Text(" из ${formatBytes(b.totalBytes)}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(8.dp))
        FractionBar(if (b.totalBytes > 0) used.toFloat() / b.totalBytes else 0f, MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f))
    }
}

private fun shortTitle(c: StorageCategory) = when (c) {
    StorageCategory.DOWNLOADS -> "Скачанное"
    StorageCategory.STREAM -> "Стриминг"
    StorageCategory.IMAGES -> "Картинки"
    StorageCategory.APP_DATA -> "Данные"
    StorageCategory.OTHER -> "Прочее"
}

@Composable
private fun MoveCard(m: MoveProgress, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).glass(RoundedCornerShape(28.dp), density = 0.45f).padding(20.dp)) {
        Text("Переносим скачанное: ${m.volume}", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(10.dp))
        if (m.total > 0) LinearProgressIndicator(progress = { m.fraction }, Modifier.fillMaxWidth()) else LinearProgressIndicator(Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        Text(
            if (m.total > 0) "${formatBytes(m.copied)} из ${formatBytes(m.total)}" else "Подготовка…",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun CategoryCard(
    c: StorageCategory, ui: StorageUi, bytes: Long?, onOpenDownloads: () -> Unit, onAsk: (Ask) -> Unit, modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).glass(RoundedCornerShape(28.dp), density = 0.45f).padding(horizontal = 20.dp, vertical = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            LegendDot(c.color)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(c.title, style = MaterialTheme.typography.titleMedium)
                Text(subtitle(c, ui), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (bytes == null) SkeletonBox(Modifier.width(56.dp).height(18.dp), RoundedCornerShape(6.dp))
            else AnimatedBytesText(bytes, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
        }
        if (c == StorageCategory.DOWNLOADS && ui.byQuality.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            val total = ui.byQuality.sumOf { it.bytes }.coerceAtLeast(1)
            ui.byQuality.forEach { q ->
                val title = runCatching { AudioQuality.valueOf(q.quality).title }.getOrDefault(q.quality)
                Column(Modifier.padding(vertical = 4.dp)) {
                    Row {
                        Text("$title · ${tracksCountText(q.count)}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        Text(formatBytes(q.bytes), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(4.dp))
                    FractionBar(q.bytes.toFloat() / total, c.color, height = 4.dp)
                }
            }
        }
        val actionable = (bytes ?: 0L) > 0L || c == StorageCategory.APP_DATA
        val busy = c in ui.clearing
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.End) {
            when (c) {
                StorageCategory.DOWNLOADS -> {
                    TextButton(onClick = onOpenDownloads, enabled = ui.downloads.isNotEmpty()) { Text("Список") }
                    TextButton(onClick = { onAsk(Ask.ClearDownloads) }, enabled = ui.downloads.isNotEmpty() && !busy) {
                        Text("Удалить всё", color = if (ui.downloads.isNotEmpty()) MaterialTheme.colorScheme.error else Color.Unspecified)
                    }
                }
                StorageCategory.APP_DATA -> TextButton(onClick = { onAsk(Ask.Clear(c)) }, enabled = !busy) { Text("Сбросить волну") }
                else -> TextButton(onClick = { onAsk(Ask.Clear(c)) }, enabled = actionable && !busy) { Text(if (busy) "Очищаем…" else "Очистить") }
            }
        }
    }
}

private fun subtitle(c: StorageCategory, ui: StorageUi): String = when (c) {
    StorageCategory.DOWNLOADS -> if (ui.downloads.isEmpty()) "Пока ничего не скачано" else tracksCountText(ui.downloads.size)
    StorageCategory.STREAM -> "Недавно слушали по сети · лимит ${streamLimitLabel(ui.streamLimitBytes)}"
    StorageCategory.IMAGES -> "Обложки, портреты, картинки"
    StorageCategory.APP_DATA -> "Волна, загрузки, статистика, настройки"
    StorageCategory.OTHER -> "Временные файлы и служебные данные"
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text.uppercase(), style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 28.dp, end = 16.dp, top = 28.dp, bottom = 10.dp),
    )
}

@Composable
private fun Group(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp)).glass(RoundedCornerShape(28.dp), density = 0.45f)) { content() }
}

@Composable
private fun Divider() {
    androidx.compose.foundation.layout.Box(Modifier.padding(horizontal = 20.dp).fillMaxWidth().height(1.dp).background(com.volna.music.ui.components.faintLine(0.08f)))
}


@Composable
private fun ValueLine(title: String, value: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun ConfirmDialog(title: String, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) }, text = { Text(text) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm, color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
private fun VolumeDialog(ui: StorageUi, onPick: (StorageVolume) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Хранить скачанное") },
        text = {
            Column {
                if (ui.volumes.size < 2) Text(
                    "SD-карта не найдена — скачанное хранится во внутренней памяти.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp),
                )
                ui.volumes.forEach { v ->
                    val selected = v.root == ui.downloadRoot
                    Row(
                        Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton) { onPick(v) }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(v.label, style = MaterialTheme.typography.bodyLarge)
                            Text("Свободно ${formatBytes(v.freeBytes)} из ${formatBytes(v.totalBytes)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
private fun MoveDialog(ui: StorageUi, volume: StorageVolume, onChoose: (move: Boolean) -> Unit, onDismiss: () -> Unit) {
    // С SD-карты обратно «только новые» не предлагаем: файлы на карте иначе перестанут находиться.
    val onlyNewAllowed = volume.root != null
    val blocked = ui.activeDownloads
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Хранить скачанное: ${volume.label}") },
        text = {
            Column {
                Text(
                    "Перенести уже скачанное (${tracksCountText(ui.downloads.size)}, ${formatBytes(ui.downloadBytes)})? " +
                        if (onlyNewAllowed) "Или оставить старые файлы на месте — тогда на ${volume.label} пойдут только новые загрузки."
                        else "Файлы вернутся во внутреннюю память.",
                )
                if (blocked) Text(
                    "Сейчас идут загрузки — перенос станет доступен, когда они закончатся.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = {
            Row {
                if (onlyNewAllowed) TextButton(onClick = { onChoose(false) }) { Text("Только новые") }
                TextButton(onClick = { onChoose(true) }, enabled = !blocked) { Text("Перенести") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}
