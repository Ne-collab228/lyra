package com.volna.music.data.download.di

import android.content.Context
import androidx.room.Room
import com.volna.music.data.download.DownloadDao
import com.volna.music.data.download.DownloadRepositoryImpl
import com.volna.music.data.download.DownloadsDatabase
import com.volna.music.domain.DownloadRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class DownloadBindingsModule {
    @Binds @Singleton
    abstract fun bindDownloads(impl: DownloadRepositoryImpl): DownloadRepository
}

@Module
@InstallIn(SingletonComponent::class)
object DownloadDatabaseModule {
    @Provides @Singleton
    fun db(@ApplicationContext context: Context): DownloadsDatabase =
        Room.databaseBuilder(context, DownloadsDatabase::class.java, "downloads.db").build()

    @Provides
    fun dao(db: DownloadsDatabase): DownloadDao = db.dao()
}
