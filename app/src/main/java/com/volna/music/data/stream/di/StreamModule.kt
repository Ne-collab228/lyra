package com.volna.music.data.stream.di

import android.content.Context
import com.volna.music.data.stream.AlternativeStore
import com.volna.music.data.stream.ClientHealth
import com.volna.music.data.stream.JsPlayer
import com.volna.music.data.stream.MusicAlternativeFinder
import com.volna.music.data.stream.NewPipeJsPlayer
import com.volna.music.data.stream.StreamResolverExtras
import com.volna.music.di.AppScope
import com.volna.music.domain.MusicRepository
import dagger.Lazy
import kotlinx.coroutines.CoroutineScope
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
    fun jsPlayer(http: OkHttpClient): JsPlayer = NewPipeJsPlayer(http)

    @Provides @Singleton
    fun playerApi(http: OkHttpClient, json: Json, auth: AuthRepository, poTokens: PoTokenProvider, js: JsPlayer) =
        PlayerApi(http, json, auth, poTokens, js)

    @Provides @Singleton
    fun health(@ApplicationContext ctx: Context): ClientHealth {
        val prefs = ctx.getSharedPreferences("volna_stream_health", Context.MODE_PRIVATE)
        return ClientHealth(object : ClientHealth.Persistence {
            override fun load(): String? = prefs.getString("stats", null)
            override fun save(text: String) { prefs.edit().putString("stats", text).apply() }
        })
    }

    @Provides @Singleton
    fun resolverImpl(
        @ApplicationContext ctx: Context, http: OkHttpClient, api: PlayerApi, auth: AuthRepository, health: ClientHealth,
        poTokens: PoTokenProvider, js: JsPlayer, music: Lazy<MusicRepository>, @AppScope scope: CoroutineScope,
    ): StreamResolverImpl {
        val prefs = ctx.getSharedPreferences("volna_stream_alt", Context.MODE_PRIVATE)
        val store = object : AlternativeStore {
            override fun load(): Map<String, String> = prefs.all.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }.toMap()
            override fun save(map: Map<String, String>) { prefs.edit().apply { clear(); map.forEach { (k, v) -> putString(k, v) } }.apply() }
        }
        return StreamResolverImpl(
            api, RangeProbe(http), NewPipeSource(http), auth, health, poTokens, js,
            MusicAlternativeFinder { music.get() }, store, scope,
        )
    }

    @Provides @Singleton
    fun resolver(impl: StreamResolverImpl): StreamResolver = impl

    @Provides @Singleton
    fun resolverExtras(impl: StreamResolverImpl): StreamResolverExtras = impl

    @Provides @Singleton
    fun reporter(http: OkHttpClient, api: PlayerApi, auth: AuthRepository): PlaybackReporter =
        PlaybackReporterImpl(http, api, auth)
}
