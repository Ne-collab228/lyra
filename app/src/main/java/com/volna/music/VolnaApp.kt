package com.volna.music

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class VolnaApp : Application() {
    @Inject lateinit var session: AppSession

    override fun onCreate() {
        super.onCreate()
        session.start()
    }
}
