package com.volna.music

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class VolnaApp : Application() {
    @Inject lateinit var session: AppSession

    override fun onCreate() {
        super.onCreate()
        com.volna.music.ui.screens.diagnostics.CrashReporter(java.io.File(filesDir, "crash/last_crash.txt"), BuildConfig.VERSION_NAME).install()
        session.start()
    }
}
