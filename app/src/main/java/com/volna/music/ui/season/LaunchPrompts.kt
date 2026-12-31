package com.volna.music.ui.season

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.volna.music.domain.AppSettings
import com.volna.music.domain.SettingsRepository
import com.volna.music.domain.ThemeMode
import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.Track
import com.volna.music.ui.components.AuraBackground
import com.volna.music.ui.components.BrandAura
import com.volna.music.ui.components.TrackRow
import com.volna.music.ui.components.brandBrush
import com.volna.music.ui.theme.VolnaTheme
import com.volna.music.ui.theme.volna
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Показан ли вопрос при входе: горячие клавиши окна ПК за ним не играют и не переключают. */
object LaunchPromptState {
    var visible by mutableStateOf(false)
}

@HiltViewModel
class SeasonViewModel @Inject constructor(private val repo: SettingsRepository) : ViewModel() {
    val settings: StateFlow<AppSettings> = repo.settings

    fun checkDate() {
        if (newYearAutoOff(repo.settings.value, SeasonClock.today()) == null) return
        viewModelScope.launch { runCatching { repo.update { newYearAutoOff(it, SeasonClock.today()) ?: it } } }
    }

    /** Счётчик показов вопроса о жанрах, каким он был до этого запуска: сам показ не убирает вопрос с экрана. */
    var genreAsksBefore by mutableStateOf<Int?>(null)
        private set

    /** Вопрос о жанрах закрыли без ответа: в этот раз больше не спрашиваем. */
    var genresDismissed by mutableStateOf(false)
        private set

    fun genresShown() {
        if (genreAsksBefore != null) return
        genreAsksBefore = repo.settings.value.genreAsks
        viewModelScope.launch { runCatching { repo.update { it.copy(genreAsks = it.genreAsks + 1) } } }
    }

    fun dismissGenres() { genresDismissed = true }

    fun answerGenres(enable: Boolean) {
        viewModelScope.launch { runCatching { repo.update { answerGenres(it, enable) } } }
    }

    fun answerNewYear(enable: Boolean) {
        viewModelScope.launch { runCatching { repo.update { answerNewYear(it, enable) } } }
    }
}

/**
 * Вопросы при входе (см. [LaunchPrompt]) и проверка сезона. Ставится каркасом последним, поверх всего. [busy] — сейчас
 * спрашивать нельзя (знакомство, выбор артистов, полный плеер, «Волна», вход); музыка вопросами не прерывается.
 */
@Composable
fun LaunchPrompts(busy: Boolean, deferred: Boolean = false, vm: SeasonViewModel = hiltViewModel()) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    // день запуска: сезон, начавшийся посреди работы, спросит при следующем запуске
    val today = remember { SeasonClock.today() }
    LaunchedEffect(vm) {
        while (true) {
            vm.checkDate()
            delay(3_600_000)
        }
    }
    val seen = settings.copy(genreAsks = vm.genreAsksBefore ?: settings.genreAsks)
    val prompt = nextLaunchPrompt(seen, today, deferred)
        .takeUnless { busy || (it == LaunchPrompt.Genres && vm.genresDismissed) }
    LaunchedEffect(prompt) { if (prompt == LaunchPrompt.Genres) vm.genresShown() }
    DisposableEffect(prompt != null) {
        LaunchPromptState.visible = prompt != null
        onDispose { LaunchPromptState.visible = false }
    }
    when (prompt) {
        LaunchPrompt.NewYear -> NewYearPrompt(settings.theme, vm::answerNewYear)
        LaunchPrompt.Genres -> GenrePrompt(vm::answerGenres, vm::dismissGenres)
        null -> {}
    }
}

/** Вопрос о новогоднем оформлении в стиле знакомства: живой предпросмотр и две равные кнопки, ничего не выбрано. */
@Composable
fun NewYearPrompt(theme: ThemeMode, onAnswer: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    BackHandler { onAnswer(false) }
    val light = !MaterialTheme.volna.isDark
    Surface(
        modifier.fillMaxSize().semantics { paneTitle = "Новогоднее оформление" }.pointerInput(Unit) {},
        color = MaterialTheme.colorScheme.background,
    ) {
        AuraBackground(
            BrandAura, Modifier.fillMaxSize(), intensity = if (light) 0.25f else 1f,
            base = if (light) MaterialTheme.colorScheme.background else null,
        ) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    val minHeight = maxHeight
                    // не помещается (маленький экран, крупный шрифт) — прокручивается
                    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
                    Column(
                        Modifier.widthIn(max = 560.dp).fillMaxWidth().heightIn(min = minHeight).padding(horizontal = 24.dp, vertical = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                    ) {
                        VolnaTheme(theme, festive = true) { Preview() }
                        Spacer(Modifier.height(28.dp))
                        Text(
                            "С Новым годом!", textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.displaySmall.copy(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.ExtraBold),
                            modifier = Modifier.semantics { heading() },
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "Включить новогоднее оформление? Хвоя и золото, тихий снег и гирлянда поверх вашей темы. " +
                                "Выключить можно в настройках, после 31 января оно выключится само.",
                            textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    }
                }
                Row(
                    Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // одинаковые кнопки: ни один ответ не навязывается
                    Choice("Не сейчас", Modifier.weight(1f)) { onAnswer(false) }
                    Choice("Включить", Modifier.weight(1f)) { onAnswer(true) }
                }
            }
        }
    }
}

/** Пояснение одно для вопроса при входе и настроек. */
const val GENRE_NOTE = "Жанры берутся из каталога Apple (iTunes Search). Туда уходят только имена артистов, которых вы слушаете; Apple увидит и ваш IP-адрес."

/** Согласие на жанры: в стиле знакомства, две равные кнопки, ничего не выбрано. Закрытие — не согласие. */
@Composable
fun GenrePrompt(onAnswer: (Boolean) -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    BackHandler { onDismiss() }
    val light = !MaterialTheme.volna.isDark
    Surface(
        modifier.fillMaxSize().semantics { paneTitle = "Жанры в статистике" }.pointerInput(Unit) {},
        color = MaterialTheme.colorScheme.background,
    ) {
        AuraBackground(
            BrandAura, Modifier.fillMaxSize(), intensity = if (light) 0.25f else 1f,
            base = if (light) MaterialTheme.colorScheme.background else null,
        ) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    val minHeight = maxHeight
                    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
                        Column(
                            Modifier.widthIn(max = 560.dp).fillMaxWidth().heightIn(min = minHeight).padding(horizontal = 24.dp, vertical = 16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                        ) {
                            Box(Modifier.size(96.dp).clip(CircleShape).background(brandBrush()), contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.Insights, null, Modifier.size(48.dp), tint = Color(0xFF06141A))
                            }
                            Spacer(Modifier.height(28.dp))
                            Text(
                                "Жанры в статистике", textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurface,
                                style = MaterialTheme.typography.displaySmall.copy(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.ExtraBold),
                                modifier = Modifier.semantics { heading() },
                            )
                            Spacer(Modifier.height(10.dp))
                            Text(
                                "Lyra может показывать в статистике, какие жанры вы слушаете. $GENRE_NOTE\n\n" +
                                    "Аккаунт, почта и история прослушиваний не отправляются. Передумать можно в настройках.",
                                textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                Row(
                    Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Choice("Не нужно", Modifier.weight(1f)) { onAnswer(false) }
                    Choice("Определять жанры", Modifier.weight(1f)) { onAnswer(true) }
                }
            }
        }
    }
}

@Composable
private fun Choice(label: String, modifier: Modifier, onClick: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 54.dp).border(1.5.dp, ink.copy(alpha = 0.45f), CircleShape),
        colors = ButtonDefaults.buttonColors(containerColor = ink.copy(alpha = 0.10f), contentColor = ink),
    ) { Text(label, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)) }
}

private val PreviewTracks = listOf(
    Track("ny-1", "Зимний вечер", listOf(ArtistRef(null, "Северный сад")), durationMs = 204_000),
    Track("ny-2", "Огни над водой", listOf(ArtistRef(null, "Бумажный маяк")), durationMs = 187_000),
)

/** Кусочек приложения в праздничном виде из настоящих компонентов. Не нажимается. */
@Composable
private fun Preview() {
    val shape = RoundedCornerShape(28.dp)
    val bg = MaterialTheme.colorScheme.background
    Box(
        Modifier.fillMaxWidth().clip(shape).background(bg).border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f), shape)
            .clearAndSetSemantics { contentDescription = "Предпросмотр: гирлянда, снег и праздничные цвета" },
    ) {
        if (MaterialTheme.volna.isDark) AuraBackground(BrandAura, Modifier.matchParentSize(), intensity = 0.7f, base = bg)
        else SeasonSnow(Modifier.matchParentSize())
        Column(Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
            SeasonGarland()
            Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box {
                    Box(Modifier.size(40.dp).clip(CircleShape).background(brandBrush()), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Person, null, tint = Color(0xFF06141A))
                    }
                    SeasonHat(Modifier.offset((-7).dp, (-9).dp))
                }
                Spacer(Modifier.width(12.dp))
                Chip("Для вас", true)
                Spacer(Modifier.width(8.dp))
                Chip("Настроение", false)
            }
            PreviewTracks.forEach { TrackRow(it, onClick = {}) }
            // тонкая полоса прогресса: так выглядят акценты плеера
            Box(Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp).fillMaxWidth().height(4.dp).clip(CircleShape).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f))) {
                Box(Modifier.fillMaxWidth(0.55f).height(4.dp).background(brandBrush()))
            }
        }
        // касания не доходят до компонентов картинки
        Box(Modifier.matchParentSize().pointerInput(Unit) {})
    }
}

@Composable
private fun Chip(label: String, selected: Boolean) {
    Text(
        label, style = MaterialTheme.typography.labelLarge,
        color = if (selected) Color(0xFF06141A) else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.clip(CircleShape)
            .then(if (selected) Modifier.background(brandBrush()) else Modifier.background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)))
            .padding(horizontal = 14.dp, vertical = 9.dp),
    )
}
