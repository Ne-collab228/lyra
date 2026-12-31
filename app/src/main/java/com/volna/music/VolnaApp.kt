package com.volna.music

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class VolnaApp : Application() {
    @Inject lateinit var session: AppSession
    @Inject lateinit var genres: com.volna.music.data.stats.GenreService

    override fun onCreate() {
        super.onCreate()
        com.volna.music.ui.screens.diagnostics.CrashReporter(java.io.File(filesDir, "crash/last_crash.txt"), BuildConfig.VERSION_NAME).install()
        session.start()
        // жанры артистов: сама ждёт и согласия, и пока пройдёт запуск
        genres.start()
    }
}
