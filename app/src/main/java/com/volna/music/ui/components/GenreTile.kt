package com.volna.music.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Цветная плитка жанра/настроения. */
@Composable
fun GenreTile(title: String, color: Color, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.fillMaxWidth().height(96.dp)
            .clip(RoundedCornerShape(26.dp))
            .background(Color(0xFF15151A))
            .background(Brush.linearGradient(listOf(color.copy(alpha = 0.78f), color.copy(alpha = 0.16f))))
            .border(1.dp, Brush.linearGradient(listOf(Color.White.copy(alpha = 0.30f), Color.White.copy(alpha = 0.06f))), RoundedCornerShape(26.dp))
            .clickableScale(onClick = onClick),
    ) {
        Icon(
            WaveIcon, null, tint = Color.White.copy(alpha = 0.16f),
            modifier = Modifier.size(84.dp).align(Alignment.BottomEnd).offset(x = 14.dp, y = 12.dp).rotate(-12f),
        )
        Text(
            title, style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.ExtraBold),
            color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.TopStart).padding(16.dp),
        )
    }
}
