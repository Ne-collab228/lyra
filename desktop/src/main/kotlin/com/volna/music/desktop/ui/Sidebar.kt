package com.volna.music.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.volna.music.ui.theme.volna
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.volna.music.desktop.di.LocalServiceRegistry
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.ui.navigation.Route
import com.volna.music.ui.navigation.Tab

/** Навигация слева: разделы, «Волна», статистика, настройки и вход. */
@Composable
fun Sidebar(
    tab: Tab,
    top: Route?,
    waveActive: Boolean,
    onTab: (Tab) -> Unit,
    onWave: () -> Unit,
    onStats: () -> Unit,
    onLogin: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val auth = LocalServiceRegistry.current.get<AuthRepository>()
    val authState by auth.state.collectAsStateWithLifecycle()
    val checking by auth.sessionChecking.collectAsStateWithLifecycle()
    Column(
        modifier.width(232.dp).fillMaxHeight().background(if (MaterialTheme.volna.isDark) Color.Black.copy(alpha = 0.28f) else MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 12.dp, vertical = 16.dp),
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box {
                Image(painterResource("icons/lyra-logo.png"), null, Modifier.size(34.dp))
                com.volna.music.ui.season.SeasonHat(Modifier.offset((-6).dp, (-8).dp))
            }
            Spacer(Modifier.width(10.dp))
            Text("Lyra", style = MaterialTheme.typography.titleLarge)
        }
        Spacer(Modifier.height(18.dp))
        val atRoot = top == null
        Item(Icons.Rounded.Home, "Главная", tab == Tab.Home && atRoot) { onTab(Tab.Home) }
        Item(Icons.Rounded.Search, "Поиск", tab == Tab.Search && atRoot) { onTab(Tab.Search) }
        Item(Icons.Rounded.LibraryMusic, "Коллекция", tab == Tab.Collection && atRoot) { onTab(Tab.Collection) }
        Item(Icons.Rounded.GraphicEq, "Моя волна", waveActive || top == Route.Wave) { onWave() }
        Item(Icons.Rounded.Insights, "Статистика", top == Route.Stats) { onStats() }
        Item(Icons.Rounded.Settings, "Настройки", tab == Tab.Profile && atRoot) { onTab(Tab.Profile) }
        Spacer(Modifier.weight(1f))
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(onClick = onLogin).padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Person, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Column {
                when (val s = authState) {
                    is AuthState.LoggedIn -> {
                        Text(s.account.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("Аккаунт подключён", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    AuthState.Guest -> {
                        Text("Войти в аккаунт", style = MaterialTheme.typography.titleSmall)
                        Text(if (checking) "Проверяю вход…" else "Вы гость", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun Item(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    val bg = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else Color.Transparent
    // в светлой теме primary как цвет текста на своей же подложке читается плохо
    val accent = if (MaterialTheme.volna.isDark) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onPrimaryContainer
    val tint = if (selected) accent else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp).clip(RoundedCornerShape(14.dp)).background(bg).clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = tint)
        Spacer(Modifier.width(14.dp))
        Text(label, style = MaterialTheme.typography.titleSmall, color = tint)
    }
}
