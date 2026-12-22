package com.volna.music.ui.screens.stats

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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.volna.music.data.stats.PeriodKind
import com.volna.music.data.stats.StatsPeriod
import com.volna.music.ui.components.BackButton
import com.volna.music.ui.components.LocalChromeBottomPadding
import com.volna.music.ui.components.SectionHeader
import com.volna.music.ui.components.cascadeIn
import com.volna.music.ui.components.popIn
import com.volna.music.ui.navigation.LocalNavigator
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.animation.Crossfade
import com.volna.music.ui.theme.Motion

@Composable
fun StatsScreen(vm: StatsViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    StatsContent(ui, onKind = vm::selectKind, onStep = vm::step, onPick = vm::pick, onBack = nav.back)
}

private fun PeriodKind.byPeriod() = when (this) {
    PeriodKind.WEEK -> "за неделю"; PeriodKind.MONTH -> "за месяц"; PeriodKind.YEAR -> "за год"; PeriodKind.ALL -> "за всё время"
}

private fun PeriodKind.noun() = when (this) {
    PeriodKind.WEEK -> "НЕДЕЛИ"; PeriodKind.MONTH -> "МЕСЯЦА"; PeriodKind.YEAR -> "ГОДА"; PeriodKind.ALL -> "ВСЕГО ВРЕМЕНИ"
}

/** Экран «Статистика». Чистая функция состояния — удобно снимать скриншоты и кадры анимации. */
@Composable
fun StatsContent(
    ui: StatsUi,
    onKind: (PeriodKind) -> Unit,
    onStep: (Int) -> Unit,
    onPick: (StatsPeriod) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottom = LocalChromeBottomPadding.current
    val report = ui.report
    var selected by remember(ui.period) { mutableStateOf<Int?>(null) }
    var picker by remember { mutableStateOf(false) }
    val revealKey = ui.period to (report != null)
    val hero = rememberReveal(revealKey, 0, 1100)
    val chart = rememberReveal(revealKey, 150, 1000)
    val cards = rememberReveal(revealKey, 250, 700)
    val lists = rememberReveal(revealKey, 400, 1000)

    LazyColumn(
        modifier.fillMaxWidth(),
        contentPadding = PaddingValues(top = top + 8.dp, bottom = bottom + 28.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        item(key = "head") {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                BackButton(onBack)
                Text(
                    "Статистика", style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.ExtraBold),
                    modifier = Modifier.padding(start = 14.dp),
                )
            }
        }
        item(key = "switch") {
            PeriodSwitcher(ui.period.kind, onKind, Modifier.padding(horizontal = 16.dp).cascadeIn("stats/switch", 0))
        }
        if (ui.period.kind != PeriodKind.ALL) item(key = "nav") {
            PeriodNavigator(
                ui.period.title(ui.today), ui.canStepBack, ui.canStepForward,
                onBack = { onStep(-1) }, onForward = { onStep(1) },
                onTitle = if (ui.pickerOptions.size > 1) ({ picker = true }) else null,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        if (report == null) return@LazyColumn
        if (report.isEmpty) {
            item(key = "empty") { StatsEmpty(ui.hasAnyData, hero, Modifier.cascadeIn("stats/empty", 2)) }
            return@LazyColumn
        }
        item(key = "hero") {
            HeroCard(report, hero, ui.period.kind.byPeriod(), Modifier.padding(horizontal = 16.dp).cascadeIn("stats/hero", 2))
        }
        item(key = "chart") {
            Column(
                Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainer).padding(18.dp).cascadeIn("stats/chart", 3),
            ) {
                Text("Активность", style = MaterialTheme.typography.titleMedium)
                val info = selected?.let { report.buckets.getOrNull(it) }
                    ?: report.buckets.maxByOrNull { it.playedMs }?.takeIf { it.playedMs > 0 }
                Crossfade(info, animationSpec = androidx.compose.animation.core.tween(Motion.Short), label = "chartInfo") { b ->
                    Text(
                        if (b == null) " " else (if (selected != null) "" else "Пик: ") + "${b.title} · ${formatListening(b.playedMs)}",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(14.dp))
                ActivityChart(report.buckets, chart, selected, { selected = it })
            }
        }
        report.artistOfPeriod?.let { a ->
            item(key = "artist") {
                FeatureCard(
                    "ИСПОЛНИТЕЛЬ ${ui.period.kind.noun()}", a.name, a.topTrackTitle?.let { "Чаще всего: $it" }.orEmpty(),
                    formatListening(a.playedMs), playsText(a.plays), a.coverUrl, a.name, circle = true, reveal = cards,
                    modifier = Modifier.padding(horizontal = 16.dp).cascadeIn("stats/artist", 4),
                )
            }
        }
        report.trackOfPeriod?.let { t ->
            item(key = "track") {
                FeatureCard(
                    "ТРЕК ${ui.period.kind.noun()}", t.title, t.artistsText,
                    formatListening(t.playedMs), playsText(t.plays), t.coverUrl, t.videoId, circle = false, reveal = cards,
                    modifier = Modifier.padding(horizontal = 16.dp).cascadeIn("stats/track", 5),
                )
            }
        }
        if (report.topArtists.size > 1) item(key = "topArtists") {
            Column(Modifier.cascadeIn("stats/topArtists", 6)) {
                SectionHeader("Топ исполнителей", subtitle = "по времени")
                Spacer(Modifier.height(10.dp))
                TopArtistsCard(report.topArtists, lists, Modifier.padding(horizontal = 16.dp))
            }
        }
        if (report.topTracks.size > 1) item(key = "topTracks") {
            Column(Modifier.cascadeIn("stats/topTracks", 7)) {
                SectionHeader("Топ треков", subtitle = "по прослушиваниям")
                Spacer(Modifier.height(10.dp))
                TopTracksCard(report.topTracks, lists, Modifier.padding(horizontal = 16.dp))
            }
        }
        if (report.topGenres.isNotEmpty() || report.topMoods.isNotEmpty()) item(key = "genres") {
            Column(Modifier.cascadeIn("stats/genres", 8)) {
                SectionHeader("Жанры и настроения", subtitle = "из «Моей волны»")
                Spacer(Modifier.height(10.dp))
                GenresCard(report.topGenres, report.topMoods, lists, Modifier.padding(horizontal = 16.dp))
            }
        }
        item(key = "wave") {
            WaveCard(report.wave, lists, Modifier.padding(horizontal = 16.dp).cascadeIn("stats/wave", 9))
        }
        item(key = "foot") {
            Text(
                "Статистика хранится только ${com.volna.music.ui.LocalDeviceWords.current.onThis} и не зависит от сети и входа в аккаунт. Экспорт и сброс — в настройках.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 8.dp),
            )
        }
    }
    if (picker) PeriodPicker(ui, onPick = { onPick(it); picker = false }, onDismiss = { picker = false })
}

@Composable
private fun PeriodNavigator(
    title: String, canBack: Boolean, canForward: Boolean,
    onBack: () -> Unit, onForward: () -> Unit, onTitle: (() -> Unit)?, modifier: Modifier = Modifier,
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack, enabled = canBack) {
            Icon(Icons.Rounded.ChevronLeft, "Предыдущий период", tint = if (canBack) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline)
        }
        Crossfade(title, Modifier.weight(1f), animationSpec = androidx.compose.animation.core.tween(Motion.Short), label = "periodTitle") { t ->
            Text(
                t, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold), textAlign = TextAlign.Center,
                color = if (onTitle != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.fillMaxWidth().clip(CircleShape).then(if (onTitle != null) Modifier.clickable(onClick = onTitle) else Modifier).padding(vertical = 10.dp),
            )
        }
        IconButton(onClick = onForward, enabled = canForward) {
            Icon(Icons.Rounded.ChevronRight, "Следующий период", tint = if (canForward) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline)
        }
    }
}

@Composable
private fun PeriodPicker(ui: StatsUi, onPick: (StatsPeriod) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        modifier = Modifier.popIn(),
        onDismissRequest = onDismiss,
        title = { Text(if (ui.period.kind == PeriodKind.YEAR) "Выберите год" else "Выберите месяц") },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                items(ui.pickerOptions) { p ->
                    val current = p == ui.period
                    Text(
                        p.title(ui.today), style = MaterialTheme.typography.titleSmall.copy(fontWeight = if (current) FontWeight.ExtraBold else FontWeight.Medium),
                        color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onPick(p) }.padding(horizontal = 12.dp, vertical = 14.dp),
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
    )
}
