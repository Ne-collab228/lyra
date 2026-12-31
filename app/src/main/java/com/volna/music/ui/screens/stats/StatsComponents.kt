package com.volna.music.ui.screens.stats

import com.volna.music.ui.components.faintLine
import androidx.compose.material3.OutlinedButton
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.volna.music.data.stats.ArtistStat
import com.volna.music.data.stats.BucketStat
import com.volna.music.data.stats.PeriodKind
import com.volna.music.data.stats.StatsReport
import com.volna.music.data.stats.TagStat
import com.volna.music.data.stats.TrackStat
import com.volna.music.data.stats.WaveStats
import com.volna.music.ui.components.Cover
import com.volna.music.ui.components.WaveIcon
import com.volna.music.ui.components.aura
import com.volna.music.ui.components.clickableScale
import com.volna.music.ui.components.rememberCoverPalette
import com.volna.music.ui.theme.Aura
import com.volna.music.ui.theme.Lagoon
import com.volna.music.ui.theme.volna
import com.volna.music.ui.theme.Motion

private val Sun = Color(0xFFFFC045)
private val Pink = Color(0xFFFF5FA2)
private val CardShape = RoundedCornerShape(28.dp)
private val TnumStyle = TextStyle(fontFamily = com.volna.music.ui.theme.Manrope, fontFeatureSettings = "tnum")

// ───────────── Переключатель периода ─────────────

private val kinds = listOf(PeriodKind.WEEK to "Неделя", PeriodKind.MONTH to "Месяц", PeriodKind.YEAR to "Год", PeriodKind.ALL to "Всё время")

/** Сегментированный переключатель: брендовый «язычок» плавно съезжает на выбранный период. */
@Composable
fun PeriodSwitcher(selected: PeriodKind, onSelect: (PeriodKind) -> Unit, modifier: Modifier = Modifier) {
    val index = kinds.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    val pos = animateFloatAsState(index.toFloat(), tween(Motion.Medium, easing = Motion.Emphasized), label = "periodPos")
    BoxWithConstraints(
        modifier.fillMaxWidth().height(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(3.dp),
    ) {
        val seg = maxWidth / kinds.size
        Box(
            Modifier.width(seg).fillMaxSize().graphicsLayer { translationX = pos.value * seg.toPx() }
                .clip(CircleShape).background(Brush.linearGradient(Aura.Brand)),
        )
        Row(Modifier.fillMaxSize()) {
            kinds.forEach { (k, label) ->
                val active = k == selected
                val color by animateColorAsState(if (active) Color(0xFF06141A) else MaterialTheme.colorScheme.onSurface, tween(Motion.Short), label = "periodFg")
                Box(
                    Modifier.weight(1f).fillMaxSize().clip(CircleShape).clickableScale { onSelect(k) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold), color = color, maxLines = 1)
                }
            }
        }
    }
}

// ───────────── Крупный итог ─────────────

/** Большой счётчик «сколько слушал» на фирменном градиенте. Числа бегут от нуля до значения. */
@Composable
fun HeroCard(report: StatsReport, reveal: State<Float>, periodLabel: String, modifier: Modifier = Modifier) {
    Box(
        modifier.fillMaxWidth().clip(RoundedCornerShape(32.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF6A4DFF), Color(0xFF2E6FF2), Color(0xFF12BFAE))))
            .drawBehind {
                drawCircle(Color.White.copy(alpha = 0.10f), size.width * 0.42f, Offset(size.width * 0.95f, -size.height * 0.05f))
                drawCircle(Color.White.copy(alpha = 0.07f), size.width * 0.30f, Offset(size.width * 0.05f, size.height * 1.02f))
            }
            .padding(horizontal = 24.dp, vertical = 24.dp),
    ) {
        Column {
            Text(
                "Вы слушали $periodLabel", style = MaterialTheme.typography.labelLarge, color = Color.White.copy(alpha = 0.82f),
            )
            Spacer(Modifier.height(6.dp))
            AnimatedDuration(report.totalPlayedMs, reveal)
            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MiniStat(report.plays, "прослуш.", reveal, Modifier.weight(1f))
                MiniStat(report.distinctTracks, "треков", reveal, Modifier.weight(1f))
                MiniStat(report.distinctArtists, "исполн.", reveal, Modifier.weight(1f))
                MiniStat(report.activeDays, "дней", reveal, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun AnimatedDuration(totalMs: Long, reveal: State<Float>) {
    // читаем reveal только здесь: перекомпонуется лишь этот блок
    val ms = (totalMs * reveal.value).toLong()
    val totalMin = ms / 60_000
    val h = totalMin / 60
    val m = totalMin % 60
    val big = TnumStyle.copy(fontSize = 64.sp, lineHeight = 68.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
    val unit = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, color = Color.White.copy(alpha = 0.85f))
    Row(verticalAlignment = Alignment.Bottom) {
        if (totalMs >= 3_600_000L) {
            Text("$h", style = big)
            Text(" ч ", style = unit, modifier = Modifier.padding(bottom = 10.dp))
        }
        if (totalMs >= 60_000L) {
            Text("$m", style = big)
            Text(" мин", style = unit, modifier = Modifier.padding(bottom = 10.dp))
        } else {
            Text("${ms / 1000}", style = big)
            Text(" сек", style = unit, modifier = Modifier.padding(bottom = 10.dp))
        }
    }
}

@Composable
private fun MiniStat(value: Int, label: String, reveal: State<Float>, modifier: Modifier = Modifier) {
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(alpha = 0.18f)).padding(horizontal = 10.dp, vertical = 10.dp),
    ) {
        Text("${(value * reveal.value).toInt()}", style = TnumStyle.copy(fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, color = Color.White), maxLines = 1)
        Text(label, style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.75f), maxLines = 1)
    }
}

// ───────────── График ─────────────

/** Столбчатый график на Canvas: столбцы растут снизу каскадом, нажатие выбирает столбец. */
@Composable
fun ActivityChart(
    buckets: List<BucketStat>,
    reveal: State<Float>,
    selected: Int?,
    onSelect: (Int?) -> Unit,
    modifier: Modifier = Modifier,
    height: androidx.compose.ui.unit.Dp = 168.dp,
) {
    val measurer = rememberTextMeasurer()
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val gridColor = faintLine(0.06f)
    val stubColor = faintLine(0.08f)
    val peak = remember(buckets) { buckets.indices.maxByOrNull { buckets[it].playedMs }?.takeIf { buckets[it].playedMs > 0 } }
    val maxMs = (buckets.maxOfOrNull { it.playedMs } ?: 0L).coerceAtLeast(1L)
    val n = buckets.size
    val labelStep = when { n <= 12 -> 1; n <= 16 -> 2; else -> 5 }
    val labelStyle = remember(labelColor) { TextStyle(fontFamily = com.volna.music.ui.theme.Manrope, color = labelColor, fontSize = 10.sp, fontWeight = FontWeight.SemiBold) }
    val sel = animateFloatAsState(selected?.toFloat() ?: -1f, tween(Motion.Short), label = "chartSel")
    Canvas(
        modifier.fillMaxWidth().height(height)
            .pointerInput(n) {
                detectTapGestures { off ->
                    if (n == 0) return@detectTapGestures
                    val i = (off.x / size.width * n).toInt().coerceIn(0, n - 1)
                    onSelect(if (i == selected) null else i)
                }
            }
            .semantics { contentDescription = "График активности" },
    ) {
        val labelH = 20.dp.toPx()
        val chartH = size.height - labelH
        val slot = size.width / n
        val barW = (slot * 0.62f).coerceAtMost(28.dp.toPx())
        val radius = (barW / 2f).coerceAtMost(7.dp.toPx())
        val p = reveal.value
        for (g in 0..2) {
            val y = chartH * g / 2f
            drawLine(gridColor, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
        }
        val stub = 3.dp.toPx()
        for (i in 0 until n) {
            val b = buckets[i]
            val local = staggered(p, i, n, 0.55f)
            val eased = 1f - (1f - local) * (1f - local) * (1f - local)
            val full = if (b.playedMs <= 0) stub else (stub + (chartH - stub) * (b.playedMs.toFloat() / maxMs)).coerceAtMost(chartH)
            val h = (full * eased).coerceAtLeast(if (b.playedMs <= 0) stub * local else 0f)
            val x = slot * i + (slot - barW) / 2f
            val emphasized = i == (if (sel.value >= 0f) sel.value.toInt() else peak)
            if (b.playedMs <= 0) {
                drawRoundRect(stubColor.copy(alpha = stubColor.alpha * local), Offset(x, chartH - h), Size(barW, h), CornerRadius(radius))
            } else {
                val top = chartH - h
                val brush = Brush.verticalGradient(
                    listOf(Lagoon.Violet, Lagoon.Blue, Lagoon.Aqua), startY = chartH - full, endY = chartH,
                )
                drawRoundRect(brush, Offset(x, top), Size(barW, h), CornerRadius(radius), alpha = if (emphasized) 1f else 0.55f)
            }
            if (i % labelStep == 0 || i == n - 1 && labelStep == 1) {
                val layout = measurer.measure(b.label, labelStyle, maxLines = 1)
                drawText(layout, topLeft = Offset(x + barW / 2f - layout.size.width / 2f, chartH + 5.dp.toPx()))
            }
        }
    }
}

// ───────────── Исполнитель и трек периода ─────────────

/** Крупная карточка «героя» периода: градиент из палитры обложки, обложка «выплывает» при появлении. */
@Composable
fun FeatureCard(
    kicker: String,
    title: String,
    subtitle: String,
    meta: String,
    metaSub: String,
    coverUrl: String?,
    seed: String,
    circle: Boolean,
    reveal: State<Float>,
    modifier: Modifier = Modifier,
) {
    val palette = rememberCoverPalette(coverUrl, seed)
    val c1 = palette.vibrant.aura(0.40f, 0.85f)
    val c2 = palette.dominant.aura(0.20f, 0.6f)
    Box(
        modifier.fillMaxWidth().clip(RoundedCornerShape(32.dp))
            .background(Brush.linearGradient(listOf(c1, c2, Color(0xFF0A0A0C)), Offset(0f, 0f), Offset(900f, 700f)))
            .padding(22.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(kicker, style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 1.4.sp, fontWeight = FontWeight.Bold), color = Color.White.copy(alpha = 0.75f))
                Spacer(Modifier.height(8.dp))
                Text(
                    title, style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.ExtraBold, lineHeight = 32.sp),
                    color = Color.White, maxLines = 3, overflow = TextOverflow.Ellipsis,
                )
                if (subtitle.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.78f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(14.dp))
                Column(
                    Modifier.clip(RoundedCornerShape(18.dp)).background(Color.Black.copy(alpha = 0.28f)).padding(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Text(meta, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold), color = Color.White, maxLines = 1)
                    Text(metaSub, style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.78f), maxLines = 1)
                }
            }
            Spacer(Modifier.width(16.dp))
            Cover(
                coverUrl, seed,
                Modifier.size(112.dp).graphicsLayer {
                    val p = reveal.value
                    val s = 0.6f + 0.4f * p
                    scaleX = s; scaleY = s; alpha = p
                    rotationZ = (1f - p) * -8f
                },
                shape = if (circle) CircleShape else RoundedCornerShape(22.dp),
            )
        }
    }
}

// ───────────── Топы ─────────────

private val rankColors = listOf(Sun, Color(0xFFD0D4DC), Color(0xFFE59A5E))
/** Те же золото, серебро и бронза для светлой темы: контраст с карточкой не ниже 4,5:1. */
private val rankColorsLight = listOf(Color(0xFF855600), Color(0xFF565E70), Color(0xFF9A4A14))

@Composable
private fun RankRow(
    rank: Int, title: String, subtitle: String, coverUrl: String?, seed: String, circle: Boolean,
    fraction: Float, accent: Color, modifier: Modifier = Modifier,
) {
    Row(modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "$rank", style = TnumStyle.copy(fontSize = 18.sp, fontWeight = FontWeight.ExtraBold),
            color = (if (MaterialTheme.volna.isDark) rankColors else rankColorsLight).getOrNull(rank - 1) ?: MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
            modifier = Modifier.width(30.dp),
        )
        Cover(coverUrl, seed, Modifier.size(48.dp), shape = if (circle) CircleShape else RoundedCornerShape(12.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(6.dp))
            Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(faintLine(0.07f))) {
                Box(
                    Modifier.fillMaxWidth().fillMaxSize()
                        .graphicsLayer { scaleX = fraction.coerceIn(0f, 1f); transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0.5f) }
                        .clip(CircleShape).background(accent),
                )
            }
        }
    }
}

@Composable
fun TopArtistsCard(artists: List<ArtistStat>, reveal: State<Float>, modifier: Modifier = Modifier) {
    val top = artists.firstOrNull()?.playedMs?.coerceAtLeast(1L) ?: 1L
    Column(modifier.fillMaxWidth().clip(CardShape).background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 18.dp, vertical = 12.dp)) {
        artists.forEachIndexed { i, a ->
            val f = staggered(reveal.value, i, artists.size, 0.5f)
            RankRow(
                i + 1, a.name, "${formatListening(a.playedMs)} · ${playsText(a.plays)}", a.coverUrl, a.name, true,
                a.playedMs.toFloat() / top * f, Lagoon.Aqua, Modifier.graphicsLayer { alpha = f },
            )
        }
    }
}

@Composable
fun TopTracksCard(tracks: List<TrackStat>, reveal: State<Float>, modifier: Modifier = Modifier) {
    val top = tracks.firstOrNull()?.plays?.coerceAtLeast(1) ?: 1
    Column(modifier.fillMaxWidth().clip(CardShape).background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 18.dp, vertical = 12.dp)) {
        tracks.forEachIndexed { i, t ->
            val f = staggered(reveal.value, i, tracks.size, 0.5f)
            RankRow(
                i + 1, t.title, "${t.artistsText.ifBlank { "Неизвестный исполнитель" }} · ${t.plays}× · ${formatListening(t.playedMs)}",
                t.coverUrl, t.videoId, false, t.plays.toFloat() / top * f, Lagoon.Violet, Modifier.graphicsLayer { alpha = f },
            )
        }
    }
}

// ───────────── Жанры и настроения ─────────────

private fun percent(part: Long, total: Long): String {
    val p = Math.round(part * 100.0 / total.coerceAtLeast(1L))
    return if (p == 0L && part > 0) "<1 %" else "$p %"
}

private val moodColors = mapOf("energetic" to Color(0xFFFF6F91), "happy" to Sun, "calm" to Lagoon.Aqua, "sad" to Lagoon.Violet)

@Composable
fun GenresCard(report: StatsReport, reveal: State<Float>, modifier: Modifier = Modifier, onEnable: () -> Unit = {}) {
    val genres = report.topGenres
    val moods = report.topMoods
    Column(
        modifier.fillMaxWidth().clip(CardShape).background(MaterialTheme.colorScheme.surfaceContainer).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (!report.genresEnabled) {
            Text(
                "Жанры не определяются. Lyra может узнавать их в каталоге Apple: туда уйдут только имена артистов, которых вы слушаете (и ваш IP-адрес).",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = onEnable) { Text("Включить жанры") }
        }
        val total = report.totalPlayedMs.coerceAtLeast(1L)
        val covered = report.genreCoveredMs.coerceAtLeast(1L)
        // ещё не спрошено заметное время — картина пока неполная
        val pending = report.genrePendingMs * 5 > total
        if (report.genresEnabled && genres.isEmpty()) {
            Text(
                if (report.genrePendingMs > 0) "Жанры ещё определяются: это идёт понемногу в фоне." else "Жанры ваших артистов в каталоге Apple не нашлись.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (genres.isNotEmpty()) {
            if (pending) Text("Жанры ещё определяются.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val top = genres.first().playedMs.coerceAtLeast(1L)
            genres.take(6).forEachIndexed { i, g ->
                val f = staggered(reveal.value, i, genres.take(6).size, 0.5f)
                Column(Modifier.graphicsLayer { alpha = f }) {
                    Row {
                        Text(g.label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${percent(g.playedMs, covered)} · ${formatListening(g.playedMs)}",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(5.dp))
                    Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(faintLine(0.07f))) {
                        Box(
                            Modifier.fillMaxSize()
                                .graphicsLayer { scaleX = (g.playedMs.toFloat() / top * f).coerceIn(0f, 1f); transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0.5f) }
                                .clip(CircleShape).background(Brush.horizontalGradient(listOf(Lagoon.Blue, Lagoon.Violet))),
                        )
                    }
                }
            }
        }
        if (genres.isNotEmpty()) {
            Text(
                "Учтено ${percent(report.genreCoveredMs, total)} времени · жанры по данным Apple Music (iTunes Search)",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (moods.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text("Настроение", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val sum = moods.sumOf { it.playedMs }.coerceAtLeast(1L).toFloat()
            Canvas(Modifier.fillMaxWidth().height(14.dp).clip(CircleShape)) {
                var x = 0f
                val gap = 2.dp.toPx()
                moods.forEach { m ->
                    val w = size.width * (m.playedMs / sum) * reveal.value
                    drawRect(moodColors[m.tag.substringAfter(':')] ?: Lagoon.Blue, Offset(x, 0f), Size((w - gap).coerceAtLeast(0f), size.height))
                    x += w
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                moods.chunked(2).forEach { pair ->
                    Row {
                        pair.forEach { m ->
                            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(8.dp).clip(CircleShape).background(moodColors[m.tag.substringAfter(':')] ?: Lagoon.Blue))
                                Spacer(Modifier.width(6.dp))
                                Text("${m.label} ${(m.playedMs / sum * 100).toInt()}%", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                            }
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

// ───────────── «Моя волна» ─────────────

@Composable
fun WaveCard(wave: WaveStats, reveal: State<Float>, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(32.dp))
            .background(Brush.linearGradient(listOf(Color(0xFFE0407F), Color(0xFFFF7A3D), Color(0xFFFFB347)).map { it.copy(alpha = 0.92f) }))
            .drawBehind {
                drawCircle(Color.White.copy(alpha = 0.10f), size.width * 0.38f, Offset(size.width * 0.02f, -size.height * 0.05f))
                drawCircle(Color.White.copy(alpha = 0.07f), size.width * 0.3f, Offset(size.width, size.height * 0.9f))
            }
            .padding(22.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(WaveIcon, null, Modifier.size(22.dp), tint = Color.White)
            Spacer(Modifier.width(8.dp))
            Text("Моя волна", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold), color = Color.White)
        }
        if (wave.isEmpty) {
            Spacer(Modifier.height(10.dp))
            Text(
                "За этот период волна не играла. Нажмите «Играть» на главной — здесь появятся время, лайки и новые исполнители.",
                style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.9f),
            )
            return@Column
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            WaveTime(wave.playedMs, reveal)
            Spacer(Modifier.width(12.dp))
            Text(
                tracksText(wave.plays), style = MaterialTheme.typography.titleMedium, color = Color.White.copy(alpha = 0.92f),
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            WaveTile(Icons.Rounded.ThumbUp, wave.liked, "лайков", reveal, Modifier.weight(1f))
            WaveTile(Icons.Rounded.PlaylistAdd, wave.addedToPlaylists, "в плейлисты", reveal, Modifier.weight(1f))
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            WaveTile(Icons.Rounded.Download, wave.downloaded, "скачано", reveal, Modifier.weight(1f))
            WaveTile(Icons.Rounded.PersonAdd, wave.newArtists, "новых исполнителей", reveal, Modifier.weight(1f))
        }
    }
}

@Composable
private fun WaveTime(ms: Long, reveal: State<Float>) {
    val v = (ms * reveal.value).toLong()
    Text(formatListening(v), style = TnumStyle.copy(fontSize = 40.sp, lineHeight = 44.sp, fontWeight = FontWeight.ExtraBold, color = Color.White))
}

@Composable
private fun WaveTile(icon: ImageVector, value: Int, label: String, reveal: State<Float>, modifier: Modifier = Modifier) {
    Row(
        modifier.clip(RoundedCornerShape(18.dp)).background(Color.Black.copy(alpha = 0.2f)).padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = Color.White)
        Spacer(Modifier.width(10.dp))
        Column {
            Text("${(value * reveal.value).toInt()}", style = TnumStyle.copy(fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, color = Color.White))
            Text(label, style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.85f), maxLines = 2, lineHeight = 13.sp)
        }
    }
}

// ───────────── Пустое состояние ─────────────

/** Пустая статистика: призрачные столбики вырастают и затихают, текст — тёплый, без ошибок. */
@Composable
fun StatsEmpty(anyData: Boolean, reveal: State<Float>, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        val heights = remember { listOf(0.35f, 0.6f, 0.45f, 0.85f, 0.55f, 0.95f, 0.5f, 0.7f, 0.4f) }
        Canvas(Modifier.size(width = 220.dp, height = 110.dp)) {
            val slot = size.width / heights.size
            val bw = slot * 0.56f
            heights.forEachIndexed { i, hh ->
                val f = staggered(reveal.value, i, heights.size, 0.6f)
                val h = size.height * hh * f
                drawRoundRect(
                    Brush.verticalGradient(listOf(Lagoon.Violet, Lagoon.Aqua), startY = size.height - size.height * hh, endY = size.height),
                    Offset(slot * i + (slot - bw) / 2f, size.height - h), Size(bw, h), CornerRadius(bw / 2f), alpha = 0.28f,
                )
            }
        }
        Spacer(Modifier.height(20.dp))
        Text(
            if (anyData) "В этом периоде тишина" else "Здесь будет ваша музыка в цифрах",
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.ExtraBold), textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            if (anyData) "Выберите другой период или включите что-нибудь — всё, что играет, учитывается сразу."
            else "Просто слушайте: часы, любимые исполнители и треки, итоги «Моей волны» начнут копиться с первой песни. Учёт идёт ${com.volna.music.ui.LocalDeviceWords.current.on} — без входа в аккаунт и без интернета.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
        )
    }
}
