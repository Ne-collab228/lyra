// ПОДМЕНА androidx.hilt:hilt-navigation-compose (см. соседнюю подмену hilt-lifecycle-viewmodel-compose).
package androidx.hilt.navigation.compose

import androidx.compose.runtime.Composable
import androidx.lifecycle.ViewModel

@Composable
inline fun <reified VM : ViewModel> hiltViewModel(key: String? = null): VM =
    androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel<VM>(key)
