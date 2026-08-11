package com.personaltrack

import android.app.Application
import com.personaltrack.data.AppContainer
import com.personaltrack.map.MapLibreInit

class PersonalTrackApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        // MapLibre must be bootstrapped before ANY MapView or OfflineManager use —
        // the offline screen can be the first map consumer on a fresh start.
        MapLibreInit.ensure(this)
        container = AppContainer(this)
    }
}
