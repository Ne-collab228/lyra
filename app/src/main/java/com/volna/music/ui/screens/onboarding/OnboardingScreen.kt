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
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.volna.music.domain.model.ArtistSummary
import com.volna.music.ui.components.Cover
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
    Box(
        modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f), MaterialTheme.colorScheme.background), endY = 900f),
        ),
    ) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Добро пожаловать", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                TextButton(onClick = onSkip) { Text("Пропустить") }
            }
            Text(
                "Кого вы любите слушать?", style = MaterialTheme.typography.displaySmall,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            Text(
                "Выберите хотя бы 5 артистов — «Моя волна» сразу подстроится под ваш вкус.",
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            SearchField(ui.query, onQuery, onSubmit = {}, onClear = { onQuery("") }, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            Box(Modifier.weight(1f)) {
                when {
                    ui.searchResults != null && ui.searchResults.isEmpty() -> Text(
                        "Ничего не нашлось", Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ui.artists is Load.Loading && ui.searchResults == null -> LazyVerticalGrid(
                        GridCells.Fixed(3), contentPadding = PaddingValues(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        items(9) { Column(horizontalAlignment = Alignment.CenterHorizontally) { SkeletonBox(Modifier.size(96.dp), CircleShape); Spacer(Modifier.height(8.dp)); SkeletonBox(Modifier.width(70.dp).height(12.dp)) } }
                    }
                    ui.artists is Load.Error && ui.searchResults == null -> ErrorState((ui.artists as Load.Error).message, onRetry, Modifier.align(Alignment.Center))
                    else -> LazyVerticalGrid(
                        GridCells.Fixed(3),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 120.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(ui.shown, key = { it.id }) { a ->
                            ArtistChoice(a, ui.selected.any { it.id == a.id }, { onToggle(a) })
                        }
                    }
                }
                Box(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(140.dp)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, MaterialTheme.colorScheme.background))),
                )
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Button(
                        onClick = onNext, enabled = ui.canContinue && !ui.saving,
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                    ) {
                        if (ui.saving) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        else Text(
                            if (ui.canContinue) "Продолжить · ${ui.selected.size}" else "Выбрано ${ui.selected.size} из ${OnboardingViewModel.MIN_ARTISTS}",
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                    if (!ui.loggedIn) TextButton(onClick = onLogin) { Text("Уже есть аккаунт YouTube? Войти и импортировать") }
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
        Box(contentAlignment = Alignment.Center) {
            Cover(artist.thumbnailUrl, artist.name, Modifier.fillMaxWidth().aspectRatioOne().padding((if (selected) 4 else 0).dp), CircleShape, icon = Icons.Rounded.Person)
            if (selected) {
                Box(
                    Modifier.fillMaxWidth().aspectRatioOne().clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.Check, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.onPrimary) }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            artist.name, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
    }
}

private fun Modifier.aspectRatioOne(): Modifier = this.then(Modifier.aspectRatio(1f))
