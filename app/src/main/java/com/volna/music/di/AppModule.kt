package com.volna.music.di

import com.volna.music.domain.PlaybackEventBus
import com.volna.music.domain.PlaybackEventBusImpl
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import android.util.Log
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Qualifier
import javax.inject.Singleton

/** Общий для всего приложения скоуп (живёт пока жив процесс). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AppScope

/**
 * Общие зависимости. Каждый модуль кладёт СВОИ привязки в собственный Hilt-модуль
 * внутри своего пакета (например, data/innertube/di/InnertubeModule.kt), а этот файл не трогает.
 */
@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides @Singleton
    fun okHttp(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    @Provides @Singleton
    fun json(): Json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true; isLenient = true }

    @Provides @Singleton @AppScope
    fun appScope(): CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> Log.e("AppScope", "Необработанное исключение в корутине", e) },
    )
}

@Module
@InstallIn(SingletonComponent::class)
abstract class EventBusModule {
    @Binds @Singleton
    abstract fun bindBus(impl: PlaybackEventBusImpl): PlaybackEventBus
}
