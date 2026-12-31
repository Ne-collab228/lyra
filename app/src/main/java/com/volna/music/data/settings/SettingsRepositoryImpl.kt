package com.volna.music.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.volna.music.domain.AppSettings
import com.volna.music.domain.ClipMode
import com.volna.music.domain.GenreConsent
import com.volna.music.domain.model.AudioQuality
import com.volna.music.domain.SettingsRepository
import com.volna.music.domain.ThemeMode
import com.volna.music.domain.WaveActivity
import com.volna.music.domain.WaveCharacter
import com.volna.music.domain.WaveLanguage
import com.volna.music.domain.WaveMood
import com.volna.music.domain.WaveSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Настройки приложения на DataStore. Начальное значение — по умолчанию, реальное подгружается асинхронно;
 * [loaded] становится true после первого чтения (UI до этого момента не показывает онбординг/тему).
 */
class SettingsRepositoryImpl(
    private val store: DataStore<Preferences>,
    scope: CoroutineScope,
) : SettingsRepository {

    private val _settings = MutableStateFlow(AppSettings())
    override val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _loaded = MutableStateFlow(false)
    override val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    init {
        scope.launch {
            store.data
                .catch { emit(emptyPreferences()) }
                .map { it.toSettings() }
                .collect {
                    _settings.value = it
                    _loaded.value = true
                }
        }
    }

    override suspend fun update(transform: (AppSettings) -> AppSettings) {
        store.edit { prefs ->
            val next = transform(prefs.toSettings())
            prefs.write(next)
        }
    }

    internal companion object Keys {
        val StreamWifi = stringPreferencesKey("stream_quality_wifi")
        val StreamMobile = stringPreferencesKey("stream_quality_mobile")
        val DownloadQuality = stringPreferencesKey("download_quality")
        val DownloadWifiOnly = booleanPreferencesKey("download_wifi_only")
        val StorageLimit = intPreferencesKey("storage_limit_mb")
        val AutoDownloadLiked = booleanPreferencesKey("auto_download_liked")
        val SendHistory = booleanPreferencesKey("send_history")
        val Theme = stringPreferencesKey("theme")
        val WaveActivityKey = stringPreferencesKey("wave_activity")
        val WaveCharacterKey = stringPreferencesKey("wave_character")
        val WaveMoodKey = stringPreferencesKey("wave_mood")
        val WaveLanguageKey = stringPreferencesKey("wave_language")
        val OnboardingDone = booleanPreferencesKey("onboarding_done")
        val TourDone = booleanPreferencesKey("tour_done")
        val CrossfadeSeconds = intPreferencesKey("crossfade_seconds")
        val CrossfadeSkipAlbum = booleanPreferencesKey("crossfade_skip_same_album")
        val DataSaverMobile = booleanPreferencesKey("data_saver_mobile")
        val ClipModeKey = stringPreferencesKey("clip_mode")
        val NewYear = booleanPreferencesKey("new_year")
        val NewYearAsked = booleanPreferencesKey("new_year_asked")
        val NewYearOffSeason = intPreferencesKey("new_year_off_season")
        val GenreConsentKey = stringPreferencesKey("genre_consent")
        val GenreAsks = intPreferencesKey("genre_asks")
        const val ASK = "ASK"
    }
}

private inline fun <reified E : Enum<E>> String?.toEnumOrNull(): E? =
    this?.let { name -> enumValues<E>().firstOrNull { it.name == name } }

internal fun Preferences.toSettings(): AppSettings {
    val d = AppSettings()
    return AppSettings(
        streamQualityWifi = this[SettingsRepositoryImpl.StreamWifi].toEnumOrNull<AudioQuality>() ?: d.streamQualityWifi,
        streamQualityMobile = this[SettingsRepositoryImpl.StreamMobile].toEnumOrNull<AudioQuality>() ?: d.streamQualityMobile,
        downloadQuality = when (val v = this[SettingsRepositoryImpl.DownloadQuality]) {
            null -> d.downloadQuality
            SettingsRepositoryImpl.ASK -> null
            else -> v.toEnumOrNull<AudioQuality>() ?: d.downloadQuality
        },
        downloadWifiOnly = this[SettingsRepositoryImpl.DownloadWifiOnly] ?: d.downloadWifiOnly,
        storageLimitMb = this[SettingsRepositoryImpl.StorageLimit] ?: d.storageLimitMb,
        autoDownloadLiked = this[SettingsRepositoryImpl.AutoDownloadLiked] ?: d.autoDownloadLiked,
        sendHistoryToYoutube = this[SettingsRepositoryImpl.SendHistory] ?: d.sendHistoryToYoutube,
        theme = this[SettingsRepositoryImpl.Theme].toEnumOrNull<ThemeMode>()
            ?.let { if (it == ThemeMode.DARK) ThemeMode.BLACK else it } ?: d.theme,
        wave = WaveSettings(
            activity = this[SettingsRepositoryImpl.WaveActivityKey].toEnumOrNull<WaveActivity>(),
            character = this[SettingsRepositoryImpl.WaveCharacterKey].toEnumOrNull<WaveCharacter>() ?: WaveCharacter.DEFAULT,
            mood = this[SettingsRepositoryImpl.WaveMoodKey].toEnumOrNull<WaveMood>(),
            language = this[SettingsRepositoryImpl.WaveLanguageKey].toEnumOrNull<WaveLanguage>(),
        ),
        onboardingDone = this[SettingsRepositoryImpl.OnboardingDone] ?: d.onboardingDone,
        tourDone = this[SettingsRepositoryImpl.TourDone] ?: d.tourDone,
        crossfadeSeconds = (this[SettingsRepositoryImpl.CrossfadeSeconds] ?: d.crossfadeSeconds).coerceIn(0, 12),
        crossfadeSkipSameAlbum = this[SettingsRepositoryImpl.CrossfadeSkipAlbum] ?: d.crossfadeSkipSameAlbum,
        dataSaverMobile = this[SettingsRepositoryImpl.DataSaverMobile] ?: d.dataSaverMobile,
        clipMode = this[SettingsRepositoryImpl.ClipModeKey].toEnumOrNull<ClipMode>() ?: d.clipMode,
        newYear = this[SettingsRepositoryImpl.NewYear] ?: d.newYear,
        newYearAsked = this[SettingsRepositoryImpl.NewYearAsked] ?: d.newYearAsked,
        newYearOffSeason = this[SettingsRepositoryImpl.NewYearOffSeason] ?: d.newYearOffSeason,
        genreConsent = this[SettingsRepositoryImpl.GenreConsentKey].toEnumOrNull<GenreConsent>() ?: d.genreConsent,
        genreAsks = this[SettingsRepositoryImpl.GenreAsks] ?: d.genreAsks,
    )
}

private fun <T> androidx.datastore.preferences.core.MutablePreferences.put(
    key: Preferences.Key<T>, value: T?,
) {
    if (value == null) remove(key) else this[key] = value
}

internal fun androidx.datastore.preferences.core.MutablePreferences.write(s: AppSettings) {
    this[SettingsRepositoryImpl.StreamWifi] = s.streamQualityWifi.name
    this[SettingsRepositoryImpl.StreamMobile] = s.streamQualityMobile.name
    this[SettingsRepositoryImpl.DownloadQuality] = s.downloadQuality?.name ?: SettingsRepositoryImpl.ASK
    this[SettingsRepositoryImpl.DownloadWifiOnly] = s.downloadWifiOnly
    this[SettingsRepositoryImpl.StorageLimit] = s.storageLimitMb
    this[SettingsRepositoryImpl.AutoDownloadLiked] = s.autoDownloadLiked
    this[SettingsRepositoryImpl.SendHistory] = s.sendHistoryToYoutube
    this[SettingsRepositoryImpl.Theme] = s.theme.name
    put(SettingsRepositoryImpl.WaveActivityKey, s.wave.activity?.name)
    this[SettingsRepositoryImpl.WaveCharacterKey] = s.wave.character.name
    put(SettingsRepositoryImpl.WaveMoodKey, s.wave.mood?.name)
    put(SettingsRepositoryImpl.WaveLanguageKey, s.wave.language?.name)
    this[SettingsRepositoryImpl.OnboardingDone] = s.onboardingDone
    this[SettingsRepositoryImpl.TourDone] = s.tourDone
    this[SettingsRepositoryImpl.CrossfadeSeconds] = s.crossfadeSeconds.coerceIn(0, 12)
    this[SettingsRepositoryImpl.CrossfadeSkipAlbum] = s.crossfadeSkipSameAlbum
    this[SettingsRepositoryImpl.DataSaverMobile] = s.dataSaverMobile
    this[SettingsRepositoryImpl.ClipModeKey] = s.clipMode.name
    this[SettingsRepositoryImpl.NewYear] = s.newYear
    this[SettingsRepositoryImpl.NewYearAsked] = s.newYearAsked
    this[SettingsRepositoryImpl.NewYearOffSeason] = s.newYearOffSeason
    this[SettingsRepositoryImpl.GenreConsentKey] = s.genreConsent.name
    this[SettingsRepositoryImpl.GenreAsks] = s.genreAsks
}
