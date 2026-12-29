package com.volna.music.ui.screens.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.SwipeDown
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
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
import com.volna.music.domain.AppSettings
import com.volna.music.domain.DownloadStatus
import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.LikeStatus
import com.volna.music.domain.model.Track
import com.volna.music.ui.LocalDesktopUi
import com.volna.music.ui.components.AuraBackground
import com.volna.music.ui.components.BrandAura
import com.volna.music.ui.components.CoverAccent
import com.volna.music.ui.components.Cover
import com.volna.music.ui.components.DesktopMotion
import com.volna.music.ui.components.LikeButton
import com.volna.music.ui.components.TrackRow
import com.volna.music.ui.components.brandBrush
import com.volna.music.ui.components.glass
import com.volna.music.ui.components.staggerIn
import com.volna.music.ui.screens.player.MiniPlayer
import com.volna.music.ui.screens.player.PlayerUi
import com.volna.music.domain.Bands
import com.volna.music.ui.screens.wave.LocalWaveLogoFit
import com.volna.music.ui.screens.wave.WaveLogoBackground
import com.volna.music.ui.theme.Aura
import com.volna.music.ui.theme.LocalMotionEnabled
import com.volna.music.ui.theme.volna
import kotlinx.coroutines.launch

/** Открыть знакомство с приложением из настроек. Задаёт каркас (AppRoot, LyraRoot). */
val LocalOpenTour = staticCompositionLocalOf<() -> Unit> { {} }

/**
 * Показывать ли знакомство само. Один раз: и новым (перед выбором артистов), и обновившимся. [deferred]: приложение
 * открыто по ссылке или из уведомления; тем, кто уже пользуется приложением, знакомство тогда не мешает и ждёт
 * следующего обычного запуска.
 */
fun shouldShowTour(settings: AppSettings, deferred: Boolean): Boolean =
    !settings.tourDone && !(deferred && settings.onboardingDone)

private enum class TourPage(val title: String) { Wave("Моя волна"), Library("Поиск и коллекция"), Player("Плеер"), Device(""), Account("Вход не обязателен") }

const val TOUR_PAGES = 5

/**
 * Знакомство с Lyra: несколько страниц с перелистыванием. [onClose] вызывается и по «Пропустить», и по кнопке на
 * последней странице. [fromSettings] — открыто из настроек: «назад» с первой страницы закрывает.
 */
@Composable
fun TourScreen(fromSettings: Boolean, onClose: () -> Unit, modifier: Modifier = Modifier, initialPage: Int = 0) {
    val still = LocalDesktopUi.current && DesktopMotion.still
    val motion = LocalMotionEnabled.current && !still
    val pager = rememberPagerState(initialPage) { TOUR_PAGES }
    val scope = rememberCoroutineScope()
    fun go(page: Int) {
        val p = page.coerceIn(0, TOUR_PAGES - 1)
        scope.launch { if (motion) pager.animateScrollToPage(p) else pager.scrollToPage(p) }
    }
    // targetPage: частые нажатия во время анимации не теряются
    fun next() { if (pager.targetPage >= TOUR_PAGES - 1) onClose() else go(pager.targetPage + 1) }
    fun previous() = go(pager.targetPage - 1)

    BackHandler(enabled = fromSettings || pager.targetPage > 0) { if (pager.targetPage > 0) previous() else onClose() }

    val focus = remember { FocusRequester() }
    val desktop = LocalDesktopUi.current
    LaunchedEffect(desktop) { if (desktop) focus.requestFocus() }

    val light = !MaterialTheme.volna.isDark
    Surface(
        modifier.fillMaxSize()
            .semantics { paneTitle = "Знакомство с Lyra" }
            .focusRequester(focus)
            // не перехват: кнопка в фокусе сама обрабатывает Enter
            .onKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (e.key) {
                    Key.DirectionRight -> if (pager.targetPage < TOUR_PAGES - 1) go(pager.targetPage + 1)
                    Key.DirectionLeft -> previous()
                    Key.Enter, Key.NumPadEnter -> next()
                    else -> return@onKeyEvent false
                }
                true
            }
            .focusable()
            // колесо: листает, только если страница не прокрутилась сама
            .pointerInput(Unit) {
                var last = 0L
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type != PointerEventType.Scroll) continue
                        val change = event.changes.firstOrNull() ?: continue
                        val delta = change.scrollDelta.let { if (it.y != 0f) it.y else it.x }
                        // один щелчок колеса или жест тачпада — одна страница
                        if (change.isConsumed || delta == 0f || change.uptimeMillis - last < WHEEL_PAUSE_MS) continue
                        last = change.uptimeMillis
                        change.consume()
                        if (delta > 0) go(pager.targetPage + 1) else previous()
                    }
                }
            },
        color = MaterialTheme.colorScheme.background,
    ) {
        AuraBackground(
            BrandAura, Modifier.fillMaxSize(), intensity = if (light) 0.25f else 1f,
            base = if (light) MaterialTheme.colorScheme.background else null,
        ) {
            CompositionLocalProvider(LocalMotionEnabled provides motion) {
                Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = onClose) { Text("Пропустить", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth()) { i -> PageContent(TourPage.entries[i]) }
                    Dots(pager.currentPage)
                    Row(
                        Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (pager.currentPage > 0) TextButton(onClick = { previous() }, Modifier.height(52.dp)) { Text("Назад") }
                        Button(
                            onClick = { next() }, modifier = Modifier.weight(1f).heightIn(min = 52.dp).clip(CircleShape).background(brandBrush()),
                            colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent, contentColor = Color(0xFF06141A)),
                        ) {
                            Text(
                                if (pager.currentPage < TOUR_PAGES - 1) "Далее" else if (fromSettings) "Готово" else "Начать",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            )
                        }
                    }
                }
            }
        }
    }
}

private const val WHEEL_PAUSE_MS = 350L

@Composable
private fun Dots(page: Int) {
    Row(
        Modifier.clearAndSetSemantics { contentDescription = "Страница ${page + 1} из $TOUR_PAGES" },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        repeat(TOUR_PAGES) { i ->
            Box(
                Modifier.size(width = if (i == page) 22.dp else 8.dp, height = 8.dp).clip(CircleShape)
                    .then(if (i == page) Modifier.background(brandBrush()) else Modifier.background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f))),
            )
        }
    }
}

@Composable
private fun PageContent(page: TourPage) {
    val desktop = LocalDesktopUi.current
    val title = if (page == TourPage.Device) (if (desktop) "На компьютере" else "На телефоне") else page.title
    val text = when (page) {
        TourPage.Wave -> "Бесконечный поток под ваш вкус. Палец вверх и вниз учат волну, а настроение меняется в её настройках."
        TourPage.Library -> "Ищите песни, артистов и плейлисты. Со входом в YouTube Music появятся ваши лайки и плейлисты. У артиста есть кнопка «Все треки»."
        TourPage.Player ->
            if (desktop) "Очередь, таймер сна и построчный текст: нажмите на строку, чтобы перемотать. Если у трека есть клип, он идёт на фоне без звука."
            else "Очередь, таймер сна и построчный текст: нажмите на строку, чтобы перемотать. Клип, если он есть, идёт на фоне без звука, по умолчанию только по Wi-Fi."
        TourPage.Device ->
            if (desktop) "Управляйте с клавиатуры. Правая кнопка на треке открывает меню, а в настройках можно включить сворачивание в трей."
            else "Скачивайте треки и слушайте без интернета. Плеером удобно управлять жестами."
        TourPage.Account -> "Можно слушать гостем. Войти в YouTube Music получится в любой момент в настройках."
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val minHeight = maxHeight
        // не помещается (маленький экран, крупный шрифт) — страница прокручивается
        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 560.dp).fillMaxWidth().heightIn(min = minHeight).padding(horizontal = 24.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
            ) {
                Picture(page, desktop)
                Spacer(Modifier.height(24.dp))
                Text(
                    title, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.displaySmall.copy(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.ExtraBold),
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(10.dp))
                Text(text, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Картинка страницы из настоящих компонентов с выдуманными данными. Не нажимается; для чтения с экрана — одна подпись. */
@Composable
private fun Picture(page: TourPage, desktop: Boolean) {
    val description = when (page) {
        TourPage.Wave -> "Картинка: логотип волны и кнопки «палец вниз» и «палец вверх»"
        TourPage.Library -> "Картинка: строка поиска, список треков и кнопка «Все треки»"
        TourPage.Player -> "Картинка: клип на фоне, строки текста и кнопки плеера"
        TourPage.Device -> if (desktop) "Картинка: горячие клавиши. Пробел пауза, Ctrl и стрелки влево и вправо переключают треки, вверх и вниз громкость, Ctrl F поиск, Ctrl L нравится"
        else "Картинка: скачанный трек и жесты. Смахните мини-плеер в сторону, чтобы переключить трек, вниз по плееру, чтобы свернуть, двойное касание по обложке ставит лайк"
        TourPage.Account -> "Картинка: слушать можно гостем или со входом"
    }
    Box(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = description }.focusProperties { canFocus = false }) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            when (page) {
                TourPage.Wave -> WavePicture()
                TourPage.Library -> LibraryPicture()
                TourPage.Player -> PlayerPicture()
                TourPage.Device -> if (desktop) KeysPicture() else PhonePicture()
                TourPage.Account -> AccountPicture()
            }
        }
        // заслонка: касания и наведение не доходят до компонентов картинки, но перелистывание работает
        Box(Modifier.matchParentSize().pointerInput(Unit) {})
    }
}

private fun demoTrack(id: Int, title: String, artist: String, ms: Long) =
    Track("tour-$id", title, listOf(ArtistRef(null, artist)), durationMs = ms)

private val DemoTracks = listOf(
    demoTrack(1, "Тёплый ветер", "Северный сад", 204_000),
    demoTrack(2, "Огни над водой", "Бумажный маяк", 187_000),
    demoTrack(3, "Позднее лето", "Тихий двор", 231_000),
)

@Composable
private fun Card(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(28.dp)
    Column(modifier.fillMaxWidth().clip(shape).glass(shape, density = 0.45f).padding(vertical = 10.dp), content = content)
}

@Composable
private fun WavePicture() {
    val motion = LocalMotionEnabled.current
    // один оборот фона при появлении страницы, без бесконечной анимации
    val phase = remember { Animatable(if (motion) 0.2f else 2.4f) }
    LaunchedEffect(Unit) { if (motion) phase.animateTo(2.4f, tween(2600)) }
    Box(Modifier.fillMaxWidth().height(250.dp).clip(RoundedCornerShape(32.dp)).background(Color.Black)) {
        CompositionLocalProvider(LocalWaveLogoFit provides true) {
            WaveLogoBackground(
                CoverAccent(Aura.Brand[0], Aura.Brand[2]), playing = true, phase = phase.asState(), levels = { Bands.Silent },
                modifier = Modifier.fillMaxSize(), centerY = { 0.38f },
            )
        }
        Row(
            Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(36.dp),
        ) {
            Box(Modifier.size(60.dp).staggerIn(2).clip(CircleShape).background(Color.White.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.ThumbDown, null, Modifier.size(26.dp), tint = Color.White)
            }
            Box(Modifier.size(60.dp).staggerIn(5).clip(CircleShape).background(Color.White.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                LikeButton(liked = true, onClick = {}, size = 60.dp, iconSize = 28.dp, idleTint = Color.White)
            }
        }
    }
}

@Composable
private fun Pill(icon: ImageVector, label: String, modifier: Modifier = Modifier) {
    Row(
        modifier.heightIn(min = 44.dp).glass(CircleShape, density = 0.45f).padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun LibraryPicture() {
    Card {
        Pill(Icons.Rounded.Search, "Треки и артисты", Modifier.padding(horizontal = 16.dp).fillMaxWidth())
        Spacer(Modifier.height(6.dp))
        DemoTracks.take(2).forEachIndexed { i, t -> TrackRow(t, onClick = {}, modifier = Modifier.staggerIn(i * 2)) }
        Pill(Icons.Rounded.QueueMusic, "Все треки", Modifier.padding(start = 16.dp, top = 6.dp).staggerIn(5))
    }
}

@Composable
private fun PlayerPicture() {
    Card {
        Box(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(116.dp).clip(RoundedCornerShape(20.dp))) {
            Cover(null, "Огни над водой", Modifier.fillMaxSize(), RoundedCornerShape(20.dp))
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)))
            Text(
                "Клип на фоне", style = MaterialTheme.typography.labelMedium, color = Color.White,
                modifier = Modifier.align(Alignment.BottomStart).padding(10.dp).clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
        listOf("Город засыпает понемногу", "Огни дрожат на воде", "И мы идём домой").forEachIndexed { i, line ->
            Text(
                line, textAlign = TextAlign.Center,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = if (i == 1) FontWeight.ExtraBold else FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (i == 1) 1f else 0.45f),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 3.dp).staggerIn(i * 2),
            )
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            listOf(Icons.Rounded.Lyrics, Icons.Rounded.Bedtime, Icons.Rounded.QueueMusic).forEach {
                Icon(it, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun PhonePicture() {
    Card {
        TrackRow(DemoTracks[0], onClick = {}, downloadStatus = DownloadStatus.DONE)
        MiniPlayer(
            PlayerUi(track = DemoTracks[1], positionMs = 70_000, durationMs = 187_000, like = LikeStatus.LIKE),
            onExpand = {}, onPlayPause = {}, onNext = {}, onPrevious = {}, onLike = {},
            modifier = Modifier.padding(vertical = 4.dp).staggerIn(2), scrollTitle = false,
        )
        Gesture(Icons.Rounded.SwapHoriz, "Смахните мини-плеер в сторону: другой трек", 3)
        Gesture(Icons.Rounded.SwipeDown, "Смахните плеер вниз: свернуть", 5)
        Gesture(Icons.Rounded.TouchApp, "Дважды коснитесь обложки: лайк", 7)
    }
}

@Composable
private fun Gesture(icon: ImageVector, label: String, index: Int) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 5.dp).staggerIn(index), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(12.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun KeysPicture() {
    Card {
        listOf(
            listOf("Пробел") to "пауза и воспроизведение",
            listOf("Ctrl", "← →") to "другой трек",
            listOf("Ctrl", "↑ ↓") to "громкость",
            listOf("Ctrl", "F") to "поиск",
            listOf("Ctrl", "L") to "нравится",
        ).forEachIndexed { i, (keys, label) ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 5.dp).staggerIn(i * 2), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.width(150.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) { keys.forEach { KeyCap(it) } }
                Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
private fun KeyCap(label: String) {
    Text(
        label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f))
            .padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

@Composable
private fun AccountPicture() {
    Box(Modifier.size(96.dp).clip(CircleShape).background(brandBrush()), contentAlignment = Alignment.Center) {
        Icon(Icons.Rounded.Check, null, Modifier.size(48.dp), tint = Color(0xFF06141A))
    }
    Spacer(Modifier.height(20.dp))
    Card {
        Gesture(Icons.Rounded.Search, "Гостем: поиск и «Моя волна»", 1)
        Gesture(Icons.Rounded.QueueMusic, "Со входом: ещё лайки и плейлисты", 3)
    }
}
