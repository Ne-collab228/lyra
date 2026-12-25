package com.volna.music.ui
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/** Переключатели возможностей, которых нет на какой-то платформе. На Android всё включено; desktop выключает загрузки при запуске. */
object Features {
    @JvmField @Volatile var downloads: Boolean = true
}

/** true в широком окне (desktop): в строке трека показывается альбом. */
val LocalWideRows = androidx.compose.runtime.staticCompositionLocalOf { false }

/** true в настольном окне: убираются дубли шапки (аватар и шестерёнка уже есть в боковой панели), добавляются стрелки у полок. */
val LocalDesktopUi = androidx.compose.runtime.staticCompositionLocalOf { false }

/** Ширина карточки обложки в полках; на телефоне 164 dp, на desktop растёт с окном. */
val LocalCardWidth = androidx.compose.runtime.staticCompositionLocalOf { androidx.compose.ui.unit.Dp(164f) }

/** Запрос «поставить курсор в поле поиска» (Ctrl+F на desktop). Экран поиска забирает запрос и сбрасывает [pending]. */
class SearchFocusRequest { var pending by androidx.compose.runtime.mutableStateOf(false) }
val LocalSearchFocusRequest = androidx.compose.runtime.staticCompositionLocalOf<SearchFocusRequest?> { null }

/** Слова про устройство, на котором работает приложение: на телефоне «телефон», на desktop «компьютер». */
class DeviceWords(val onThis: String = "на этом телефоне", val on: String = "на телефоне")
val LocalDeviceWords = androidx.compose.runtime.staticCompositionLocalOf { DeviceWords() }
