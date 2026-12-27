package com.example.tripexecutor

import android.app.Application
import kotlinx.coroutines.*
import com.example.tripexecutor.provider.CityAtlas
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class TripExecutorApp : Application(){
    override fun onCreate() {
        super.onCreate()
        com.example.tripexecutor.platform.DepartureChecks.watch(this)
        CoroutineScope(Dispatchers.IO).launch {
            try{ CityAtlas.index(this@TripExecutorApp) }catch(_:java.io.IOException){ /* packaged maps remain available */ }
        }
    }
}
