package com.volna.music.ui.screens.stats

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.volna.music.ui.components.Cover
import com.volna.music.ui.components.clickableScale
import com.volna.music.ui.theme.Aura
import com.volna.music.ui.theme.Lagoon

private val monthGradient = Brush.linearGradient(listOf(Color(0xFF6A4DFF), Color(0xFF2E6FF2), Color(0xFF12BFAE)))

/** Компактная карточка «Ваш месяц» на главной: часы за месяц и исполнитель месяца. Нажатие — экран статистики. */
@Composable
fun MonthCard(ui: MonthCardUi, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val reveal = rememberReveal(ui.hasData, 100, 900)
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(monthGradient)
            .clickableScale(onClick = onClick).padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                "ВАШ МЕСЯЦ · ${ui.monthTitle.uppercase()}", style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp, fontWeight = FontWeight.Bold),
                color = Color.White.copy(alpha = 0.8f), maxLines = 1,
            )
            Spacer(Modifier.height(4.dp))
            if (ui.hasData) {
                Text(
                    formatListening((ui.totalPlayedMs * reveal.value).toLong()),
                    style = TextStyle(fontFamily = com.volna.music.ui.theme.Manrope, fontFeatureSettings = "tnum", fontSize = 30.sp, lineHeight = 34.sp, fontWeight = FontWeight.ExtraBold, color = Color.White),
                    maxLines = 1,
                )
                Text(playsText(ui.plays), style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.82f))
            } else {
                Text("Пока тишина", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold), color = Color.White)
                Text("Включите музыку — здесь появятся часы и любимый исполнитель", style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.82f), maxLines = 2)
            }
        }
        if (ui.hasData && ui.artistName != null) {
            Spacer(Modifier.width(14.dp))
            Column(Modifier.width(88.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Cover(ui.artistCoverUrl, ui.artistName, Modifier.size(56.dp), shape = CircleShape)
                Spacer(Modifier.height(4.dp))
                Text(
                    ui.artistName, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = Color.White,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text("топ месяца", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.75f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        } else if (!ui.hasData) {
            Spacer(Modifier.width(12.dp))
            MiniBars(reveal.value, Modifier.size(width = 56.dp, height = 44.dp))
        }
    }
}

@Composable
private fun MiniBars(p: Float, modifier: Modifier = Modifier) {
    val hs = listOf(0.4f, 0.7f, 0.5f, 1f, 0.6f)
    Canvas(modifier) {
        val slot = size.width / hs.size
        val bw = slot * 0.6f
        hs.forEachIndexed { i, h ->
            val bh = size.height * h * (0.35f + 0.65f * p)
            drawRoundRect(Color.White.copy(alpha = 0.35f), Offset(slot * i + (slot - bw) / 2, size.height - bh), Size(bw, bh), CornerRadius(bw / 2))
        }
    }
}

/** Заметная строка «Статистика» во вкладке «Коллекция». */
@Composable
fun StatsEntryCard(onClick: () -> Unit, modifier: Modifier = Modifier) {
    // градиент полупрозрачный: в светлой теме он пастельный, белый текст на нём не виден
    val text = com.volna.music.ui.components.glassContentColor
    Row(
        modifier.fillMaxWidth().height(76.dp).clip(RoundedCornerShape(26.dp))
            .background(Brush.horizontalGradient(listOf(Lagoon.Violet.copy(alpha = 0.38f), Lagoon.Blue.copy(alpha = 0.30f), Lagoon.Aqua.copy(alpha = 0.26f))))
            .clickableScale(onClick = onClick).padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Статистика", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold), color = text)
            Text("Часы, любимые исполнители и итоги волны", style = MaterialTheme.typography.bodySmall, color = text.copy(alpha = 0.85f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(12.dp))
        val hs = listOf(0.45f, 0.75f, 0.55f, 1f, 0.65f)
        Canvas(Modifier.size(width = 46.dp, height = 34.dp)) {
            val slot = size.width / hs.size
            val bw = slot * 0.62f
            hs.forEachIndexed { i, h ->
                drawRoundRect(
                    Brush.verticalGradient(Aura.Brand.reversed(), startY = 0f, endY = size.height),
                    Offset(slot * i + (slot - bw) / 2, size.height * (1 - h)), Size(bw, size.height * h), CornerRadius(bw / 2),
                )
            }
        }
    }
}
