package com.volna.music.ui.screens.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.volna.music.domain.WaveActivity
import com.volna.music.domain.WaveCharacter
import com.volna.music.domain.WaveLanguage
import com.volna.music.domain.WaveMood
import com.volna.music.domain.WaveSettings
import com.volna.music.ui.components.PillChip
import com.volna.music.ui.components.brandBrush
import com.volna.music.ui.theme.SheetShape
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.volna.music.ui.theme.Lagoon

/** Шторка «Настроить волну». Изменения применяются сразу (debounce — в WaveViewModel). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WaveSettingsSheet(
    settings: WaveSettings,
    onChange: ((WaveSettings) -> WaveSettings) -> Unit,
    onReset: () -> Unit,
    onApply: () -> Unit,
    onDismiss: () -> Unit,
) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        containerColor = com.volna.music.ui.theme.sheetContainerColor,
        shape = SheetShape,
    ) {
        WaveSettingsContent(settings, onChange, onReset, onApply, Modifier.fillMaxWidth())
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WaveSettingsContent(
    settings: WaveSettings,
    onChange: ((WaveSettings) -> WaveSettings) -> Unit,
    onReset: () -> Unit,
    onApply: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier.background(
            Brush.verticalGradient(listOf(Lagoon.Violet.copy(alpha = 0.22f), Lagoon.Aqua.copy(alpha = 0.06f), Color.Transparent), endY = 900f),
        ),
    ) {
        Column(Modifier.navigationBarsPadding()) {
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            ) {
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("МОЯ ВОЛНА", style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("Настроить волну", style = MaterialTheme.typography.headlineSmall.copy(fontSize = 28.sp, fontWeight = FontWeight.ExtraBold))
                    }
                    TextButton(onClick = onReset, enabled = !settings.isDefault) { Text("Сбросить") }
                }
                Section("Занятие") {
                    WaveActivity.entries.forEach { a ->
                        PillChip(a.label, settings.activity == a, {
                            onChange { it.copy(activity = if (it.activity == a) null else a) }
                        }, icon = a.icon)
                    }
                }
                Section("Настроение") {
                    WaveMood.entries.forEach { m ->
                        PillChip(m.label, settings.mood == m, {
                            onChange { it.copy(mood = if (it.mood == m) null else m) }
                        })
                    }
                }
                Section("Характер") {
                    listOf(WaveCharacter.FAVORITE, WaveCharacter.DISCOVER, WaveCharacter.POPULAR).forEach { c ->
                        PillChip(c.label, settings.character == c, {
                            onChange { it.copy(character = if (it.character == c) WaveCharacter.DEFAULT else c) }
                        })
                    }
                }
                Section("Язык") {
                    WaveLanguage.entries.forEach { l ->
                        PillChip(l.label, settings.language == l, {
                            onChange { it.copy(language = if (it.language == l) null else l) }
                        })
                    }
                }
                Box(Modifier.height(12.dp))
            }
            Box(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp).height(56.dp)
                    .clip(androidx.compose.foundation.shape.CircleShape).background(brandBrush()).clickable(onClick = onApply),
                contentAlignment = Alignment.Center,
            ) { Text("Применить и слушать", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold), color = Color(0xFF06141A)) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Text(
        title, style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 20.dp, bottom = 12.dp),
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}
