package com.volna.music.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.volna.music.domain.model.ArtistRef
import com.volna.music.ui.navigation.Route
import com.volna.music.ui.navigation.UiCoordinator
import com.volna.music.ui.theme.SheetShape

/** Хост шторки «Перейти к исполнителю»: открывается через [UiCoordinator.openArtists], если артистов несколько. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtistPickerHost(coordinator: UiCoordinator) {
    val artists by coordinator.artistPicker.collectAsStateWithLifecycle()
    artists?.let { list ->
        ModalBottomSheet(
            onDismissRequest = coordinator::dismissArtistPicker,
            sheetState = rememberModalBottomSheetState(),
            containerColor = com.volna.music.ui.theme.sheetContainerColor, shape = SheetShape,
        ) {
            ArtistPickerContent(list) { a ->
                coordinator.dismissArtistPicker()
                coordinator.navigate(Route.Artist(a.id!!))
            }
        }
    }
}

/** Содержимое шторки: заголовок и список артистов; артисты без id неактивны. */
@Composable
fun ArtistPickerContent(artists: List<ArtistRef>, modifier: Modifier = Modifier, onPick: (ArtistRef) -> Unit) {
    Column(modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp).testTag("artistPicker")) {
        Text(
            "Перейти к исполнителю",
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
            modifier = Modifier.popIn().padding(horizontal = 20.dp, vertical = 8.dp),
        )
        artists.forEachIndexed { i, a ->
            val enabled = a.id != null
            Row(
                Modifier.fillMaxWidth().staggerIn(i + 1).alpha(if (enabled) 1f else 0.45f)
                    .clickable(enabled = enabled) { onPick(a) }
                    .padding(horizontal = 20.dp, vertical = 10.dp).testTag("artist:${a.id ?: a.name}"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Cover(null, a.name, Modifier.size(44.dp), CircleShape, icon = Icons.Rounded.Person)
                Spacer(Modifier.width(14.dp))
                Text(
                    a.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
