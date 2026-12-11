package com.volna.music.ui.screens.browse

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.model.BrowseEndpoint
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.Section
import com.volna.music.ui.components.BackButton
import com.volna.music.ui.components.BrowseItemRow
import com.volna.music.ui.components.EmptyState
import com.volna.music.ui.components.ErrorState
import com.volna.music.ui.components.ItemActions
import com.volna.music.ui.components.ListSkeleton
import com.volna.music.ui.components.Load
import com.volna.music.ui.components.LocalChromeBottomPadding
import com.volna.music.ui.components.SectionHeader
import com.volna.music.ui.components.Shelf
import com.volna.music.ui.components.userMessage
import com.volna.music.ui.navigation.LocalNavigator
import com.volna.music.ui.navigation.rememberItemActions
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class BrowseViewModel @Inject constructor(private val music: MusicRepository) : ViewModel() {
    private val _state = MutableStateFlow<Load<List<Section>>>(Load.Loading)
    val state: StateFlow<Load<List<Section>>> = _state
    private var loadedKey: String? = null

    fun load(endpoint: BrowseEndpoint, force: Boolean = false) {
        val key = endpoint.browseId + endpoint.params
        if (!force && loadedKey == key && _state.value is Load.Ready) return
        loadedKey = key
        _state.value = Load.Loading
        viewModelScope.launch {
            _state.value = runCatching { music.browse(endpoint) }.fold(
                { if (it.isEmpty()) Load.Error("Здесь пока ничего нет") else Load.Ready(it) },
                { Load.Error(it.userMessage()) },
            )
        }
    }
}

/** Страница «Ещё» у полки и страницы настроений/жанров. */
@Composable
fun BrowseScreen(
    browseId: String,
    params: String?,
    title: String,
    vm: BrowseViewModel = hiltViewModel(key = "browse:$browseId:$params"),
) {
    val endpoint = BrowseEndpoint(browseId, params)
    LaunchedEffect(browseId, params) { vm.load(endpoint) }
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val actions = rememberItemActions()
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottom = LocalChromeBottomPadding.current

    Column(Modifier.fillMaxSize().padding(top = top)) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            BackButton(nav.back)
            Text(title.ifBlank { "Подборка" }, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 12.dp), maxLines = 1)
        }
        when (val s = state) {
            Load.Loading -> ListSkeleton(8)
            is Load.Error -> ErrorState(s.message, { vm.load(endpoint, force = true) })
            is Load.Ready -> BrowseSections(s.data, actions, bottom)
        }
    }
}

@Composable
fun BrowseSections(sections: List<Section>, actions: ItemActions, bottom: androidx.compose.ui.unit.Dp, modifier: Modifier = Modifier) {
    LazyColumn(modifier, contentPadding = PaddingValues(bottom = bottom + 16.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        items(sections, key = { it.title + it.items.size }) { s ->
            val tracksOnly = s.items.isNotEmpty() && s.items.all { it is BrowseItem.TrackItem }
            if (tracksOnly) {
                Column {
                    SectionHeader(s.title, subtitle = s.subtitle)
                    val tracks = s.items.map { (it as BrowseItem.TrackItem).track }
                    s.items.forEach { BrowseItemRow(it, tracks, actions) }
                }
            } else {
                Shelf(s, actions)
            }
        }
    }
}
