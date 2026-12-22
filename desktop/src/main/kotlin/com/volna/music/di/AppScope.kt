package com.volna.music.di

import javax.inject.Qualifier

/** Общий для всего приложения скоуп (то же объявление, что в app/.../di/AppModule.kt, откуда Hilt-модуль в desktop не берётся). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AppScope
