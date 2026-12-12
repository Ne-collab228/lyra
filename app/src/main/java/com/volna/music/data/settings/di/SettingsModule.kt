package com.volna.music.data.settings.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import com.volna.music.data.settings.SearchHistoryStore
import com.volna.music.data.settings.SearchHistoryStoreImpl
import com.volna.music.data.settings.SettingsRepositoryImpl
import com.volna.music.di.AppScope
import com.volna.music.domain.SettingsRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class UiStore

@Module
@InstallIn(SingletonComponent::class)
object SettingsModule {
    @Provides @Singleton @UiStore
    fun dataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        ) { context.preferencesDataStoreFile("volna_ui") }

    @Provides @Singleton
    fun settings(@UiStore store: DataStore<Preferences>, @AppScope scope: CoroutineScope): SettingsRepository =
        SettingsRepositoryImpl(store, scope)

    @Provides @Singleton
    fun searchHistory(@UiStore store: DataStore<Preferences>): SearchHistoryStore = SearchHistoryStoreImpl(store)
}
