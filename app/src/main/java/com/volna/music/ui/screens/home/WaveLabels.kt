package com.volna.music.ui.screens.home

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.Laptop
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.ui.graphics.vector.ImageVector
import com.volna.music.domain.WaveActivity
import com.volna.music.domain.WaveCharacter
import com.volna.music.domain.WaveLanguage
import com.volna.music.domain.WaveMood
import com.volna.music.domain.WaveSettings

val WaveActivity.label: String
    get() = when (this) {
        WaveActivity.WAKE_UP -> "Просыпаюсь"
        WaveActivity.ROAD -> "В дороге"
        WaveActivity.WORK -> "Работаю"
        WaveActivity.WORKOUT -> "Тренируюсь"
        WaveActivity.SLEEP -> "Засыпаю"
    }

val WaveActivity.icon: ImageVector
    get() = when (this) {
        WaveActivity.WAKE_UP -> Icons.Rounded.WbSunny
        WaveActivity.ROAD -> Icons.Rounded.DirectionsCar
        WaveActivity.WORK -> Icons.Rounded.Laptop
        WaveActivity.WORKOUT -> Icons.Rounded.FitnessCenter
        WaveActivity.SLEEP -> Icons.Rounded.Bedtime
    }

val WaveMood.label: String
    get() = when (this) {
        WaveMood.ENERGETIC -> "Бодрое"
        WaveMood.HAPPY -> "Весёлое"
        WaveMood.CALM -> "Спокойное"
        WaveMood.SAD -> "Грустное"
    }

/** DEFAULT отдельной подписи не имеет. */
val WaveCharacter.label: String
    get() = when (this) {
        WaveCharacter.DEFAULT -> "Обычная"
        WaveCharacter.FAVORITE -> "Любимое"
        WaveCharacter.DISCOVER -> "Незнакомое"
        WaveCharacter.POPULAR -> "Популярное"
    }

val WaveLanguage.label: String
    get() = when (this) {
        WaveLanguage.RUSSIAN -> "Русский"
        WaveLanguage.FOREIGN -> "Иностранный"
        WaveLanguage.INSTRUMENTAL -> "Без слов"
    }

/** Короткие подписи активных параметров, например [«В дороге», «Спокойное»]. */
fun WaveSettings.activeLabels(): List<String> = listOfNotNull(
    activity?.label,
    mood?.label,
    character.takeIf { it != WaveCharacter.DEFAULT }?.label,
    language?.label,
)

fun WaveSettings.summary(): String = activeLabels().joinToString(" · ").ifBlank { "Музыка под ваше настроение" }

val WaveSettings.isDefault: Boolean get() = this == WaveSettings()
