// ПОДМЕНА: аннотация Hilt, чтобы общие ViewModel из Android-приложения компилировались без Hilt. Фабрика — com.volna.music.desktop.di.
package dagger.hilt.android.lifecycle

@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class HiltViewModel
