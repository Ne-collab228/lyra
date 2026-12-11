package com.volna.music.data.auth.di

import android.content.Context
import com.volna.music.data.auth.AuthRepositoryImpl
import com.volna.music.domain.AuthRepository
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
object AuthModule {
    @Provides @Singleton
    fun authImpl(@ApplicationContext ctx: Context, http: OkHttpClient, json: Json): AuthRepositoryImpl =
        AuthRepositoryImpl(ctx, http, json, AuthRepositoryImpl.defaultStore(ctx, json))

    @Provides @Singleton
    fun auth(impl: AuthRepositoryImpl): AuthRepository = impl
}
