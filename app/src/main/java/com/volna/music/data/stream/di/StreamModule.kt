package com.volna.music.data.stream.di

import android.content.Context
import com.volna.music.data.stream.ClientHealth
import com.volna.music.data.stream.NewPipeSource
import com.volna.music.data.stream.NoPoTokenProvider
import com.volna.music.data.stream.PlaybackReporterImpl
import com.volna.music.data.stream.PlayerApi
import com.volna.music.data.stream.PoTokenProvider
import com.volna.music.data.stream.RangeProbe
import com.volna.music.data.stream.StreamResolverImpl
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.PlaybackReporter
import com.volna.music.domain.StreamResolver
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object StreamModule {
    @Provides @Singleton
    fun poTokens(): PoTokenProvider = NoPoTokenProvider

    @Provides @Singleton
    fun playerApi(http: OkHttpClient, json: Json, auth: AuthRepository, poTokens: PoTokenProvider) =
        PlayerApi(http, json, auth, poTokens)

    @Provides @Singleton
    fun health(@ApplicationContext ctx: Context): ClientHealth {
        val prefs = ctx.getSharedPreferences("volna_stream_health", Context.MODE_PRIVATE)
        return ClientHealth(object : ClientHealth.Persistence {
            override fun load(): String? = prefs.getString("stats", null)
            override fun save(text: String) { prefs.edit().putString("stats", text).apply() }
        })
    }

    @Provides @Singleton
    fun resolver(http: OkHttpClient, api: PlayerApi, auth: AuthRepository, health: ClientHealth, poTokens: PoTokenProvider): StreamResolver =
        StreamResolverImpl(api, RangeProbe(http), NewPipeSource(http), auth, health, poTokens)

    @Provides @Singleton
    fun reporter(http: OkHttpClient, api: PlayerApi, auth: AuthRepository): PlaybackReporter =
        PlaybackReporterImpl(http, api, auth)
}
