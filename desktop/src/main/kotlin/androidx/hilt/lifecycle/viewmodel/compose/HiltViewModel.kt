// ПОДМЕНА androidx.hilt:hilt-lifecycle-viewmodel-compose: ViewModel создаёт ServiceRegistry (конструктор с @Inject) вместо Hilt.
package androidx.hilt.lifecycle.viewmodel.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.volna.music.desktop.di.LocalServiceRegistry

/**
 * Хранилище ViewModel одного экрана стека (например `artist:<id>`). Его задаёт навигация окна и очищает, когда экран
 * уходит из стека «назад»; без него такие ViewModel копились бы до закрытия окна. Если не задано, всё живёт в общем хранилище окна.
 */
val LocalScreenViewModelStoreOwner = staticCompositionLocalOf<ViewModelStoreOwner?> { null }

@Composable
inline fun <reified VM : ViewModel> hiltViewModel(key: String? = null): VM {
    val registry = LocalServiceRegistry.current
    // ViewModel с ключом (артист, альбом, плейлист, раздел) принадлежат своему экрану, без ключа — окну целиком
    val owner = (if (key != null) LocalScreenViewModelStoreOwner.current else null) ?: LocalViewModelStoreOwner.current!!
    return viewModel(VM::class, viewModelStoreOwner = owner, key = key, factory = registry.viewModelFactory())
}
