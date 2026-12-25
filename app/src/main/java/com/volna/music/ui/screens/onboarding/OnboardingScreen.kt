package com.volna.music.ui.screens.onboarding

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.volna.music.ui.theme.volna
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.volna.music.domain.model.ArtistSummary
import com.volna.music.ui.components.AuraBackground
import com.volna.music.ui.components.BrandAura
import com.volna.music.ui.components.Cover
import com.volna.music.ui.components.brandBrush
import com.volna.music.ui.components.glass
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.volna.music.ui.components.ErrorState
import com.volna.music.ui.components.Load
import com.volna.music.ui.components.SkeletonBox
import com.volna.music.ui.components.clickableScale
import com.volna.music.ui.screens.search.SearchField

@Composable
fun OnboardingScreen(onFinished: () -> Unit, onLogin: () -> Unit, vm: OnboardingViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    LaunchedEffect(ui.finished) { if (ui.finished) onFinished() }
    OnboardingContent(
        ui, onQuery = vm::onQuery, onToggle = vm::toggle, onNext = vm::next, onSkip = vm::skip,
        onRetry = vm::load, onLogin = onLogin,
    )
    if (ui.importOffer) {
        AlertDialog(
            onDismissRequest = vm::dismissOffer,
            title = { Text("Импортировать вкусы?") },
            text = { Text("Мы можем взять ваши лайки и историю прослушиваний из YouTube Music, чтобы «Моя волна» сразу играла то, что вам нравится.") },
            confirmButton = { TextButton(onClick = { vm.finish(import = true) }) { Text("Импортировать") } },
            dismissButton = { TextButton(onClick = { vm.finish(import = false) }) { Text("Не сейчас") } },
        )
    }
}

@Composable
fun OnboardingContent(
    ui: OnboardingUi,
    onQuery: (String) -> Unit,
    onToggle: (ArtistSummary) -> Unit,
    onNext: () -> Unit,
    onSkip: () -> Unit,
    onRetry: () -> Unit,
    onLogin: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // в светлой теме текст тёмный — фон берём из темы и приглушаем цветные пятна
    val light = !MaterialTheme.volna.isDark
    AuraBackground(
        BrandAura, modifier.fillMaxSize(), intensity = if (light) 0.25f else 1f,
        base = if (light) MaterialTheme.colorScheme.background else null,
    ) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "ДОБРО ПОЖАЛОВАТЬ", style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onSkip) { Text("Пропустить", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            Text(
                "Кого вы любите слушать?",
                style = MaterialTheme.typography.displaySmall.copy(fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.ExtraBold),
                modifier = Modifier.padding(horizontal = 24.dp),
            )
            Text(
                "Выберите хотя бы 5 артистов — «Моя волна» сразу подстроится под ваш вкус.",
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp),
            )
            SearchField(ui.query, onQuery, onSubmit = {}, onClear = { onQuery("") }, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            Box(Modifier.weight(1f)) {
                when {
                    ui.searchResults != null && ui.searchResults.isEmpty() -> Text(
                        "Ничего не нашлось", Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ui.artists is Load.Loading && ui.searchResults == null -> LazyVerticalGrid(
                        GridCells.Fixed(if (com.volna.music.ui.LocalWideRows.current) 6 else 3), contentPadding = PaddingValues(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        items(9) { Column(horizontalAlignment = Alignment.CenterHorizontally) { SkeletonBox(Modifier.size(96.dp), CircleShape); Spacer(Modifier.height(8.dp)); SkeletonBox(Modifier.width(70.dp).height(12.dp)) } }
                    }
                    ui.artists is Load.Error && ui.searchResults == null -> ErrorState((ui.artists as Load.Error).message, onRetry, Modifier.align(Alignment.Center))
                    else -> LazyVerticalGrid(
                        GridCells.Fixed(if (com.volna.music.ui.LocalWideRows.current) 6 else 3),
                        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 168.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(ui.shown, key = { it.id }) { a ->
                            ArtistChoice(a, ui.selected.any { it.id == a.id }, { onToggle(a) })
                        }
                    }
                }
                Box(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(190.dp)
                        .background(Brush.verticalGradient(0f to Color.Transparent, 0.55f to MaterialTheme.colorScheme.background.copy(alpha = 0.92f), 1f to MaterialTheme.colorScheme.background)),
                )
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val enabled = ui.canContinue && !ui.saving
                    Box(
                        Modifier.fillMaxWidth().height(56.dp).clip(CircleShape)
                            .then(if (enabled) Modifier.background(brandBrush()) else Modifier.glass(CircleShape, density = 0.5f))
                            .clickable(enabled = enabled, onClick = onNext),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (ui.saving) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = Color(0xFF06141A))
                        else Text(
                            if (ui.canContinue) "Продолжить · ${ui.selected.size}" else "Выбрано ${ui.selected.size} из ${OnboardingViewModel.MIN_ARTISTS}",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = if (enabled) Color(0xFF06141A) else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (!ui.loggedIn) TextButton(onClick = onLogin) { Text("Уже есть аккаунт YouTube? Войти и импортировать", textAlign = TextAlign.Center) }
                }
            }
        }
    }
}

@Composable
private fun ArtistChoice(artist: ArtistSummary, selected: Boolean, onClick: () -> Unit) {
    val scale by animateFloatAsState(if (selected) 0.94f else 1f, label = "choice")
    Column(
        Modifier.clickableScale(onClick = onClick)
            .semantics { contentDescription = artist.name; stateDescription = if (selected) "Выбрано" else "Не выбрано" },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.graphicsLayer { scaleX = scale; scaleY = scale }, contentAlignment = Alignment.BottomEnd) {
            Cover(
                artist.thumbnailUrl, artist.name,
                Modifier.fillMaxWidth().aspectRatioOne().then(
                    if (selected) Modifier.border(3.dp, brandBrush(), CircleShape).padding(5.dp) else Modifier,
                ),
                CircleShape,
            )
            if (selected) {
                Box(
                    Modifier.size(28.dp).clip(CircleShape).background(brandBrush()),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.Check, null, Modifier.size(18.dp), tint = Color(0xFF06141A)) }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            artist.name, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

private fun Modifier.aspectRatioOne(): Modifier = this.then(Modifier.aspectRatio(1f))
