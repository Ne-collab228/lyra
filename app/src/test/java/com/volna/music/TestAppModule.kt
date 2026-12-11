package com.volna.music

import com.volna.music.di.AppModule
import com.volna.music.di.AppScope
import dagger.Module
import dagger.Provides
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import javax.inject.Singleton

/** Сетевой слой для теста запуска: все запросы получают 503, сеть не трогается. Остальной граф Hilt — настоящий. */
@Module
@TestInstallIn(components = [SingletonComponent::class], replaces = [AppModule::class])
object TestAppModule {
    /** Все запросы, которые «ушли в сеть» за время теста. */
    val requests = java.util.concurrent.CopyOnWriteArrayList<String>()

    @Provides @Singleton
    fun okHttp(): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(Interceptor { chain ->
            val req = chain.request()
            requests += req.url.toString()
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(503).message("Service Unavailable")
                .body("{}".toResponseBody()).build()
        })
        .build()

    @Provides @Singleton
    fun json(): Json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true; isLenient = true }

    @Provides @Singleton @AppScope
    fun appScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
}
