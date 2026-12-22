// ПОДМЕНА androidx.hilt:hilt-lifecycle-viewmodel-compose: ViewModel создаёт ServiceRegistry (конструктор с @Inject) вместо Hilt.
package androidx.hilt.lifecycle.viewmodel.compose

import androidx.compose.runtime.Composable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.volna.music.desktop.di.LocalServiceRegistry

@Composable
inline fun <reified VM : ViewModel> hiltViewModel(key: String? = null): VM {
    val registry = LocalServiceRegistry.current
    return viewModel(VM::class, key = key, factory = registry.viewModelFactory())
}
