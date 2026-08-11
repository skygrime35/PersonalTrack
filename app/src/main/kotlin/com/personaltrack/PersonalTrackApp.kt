package com.personaltrack

import android.app.Application
import com.personaltrack.data.AppContainer

class PersonalTrackApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
