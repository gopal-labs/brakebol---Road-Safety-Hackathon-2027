package com.brakebol.app

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.brakebol.app.data.sync.SyncScheduler
import dagger.hilt.android.HiltAndroidApp
import org.maplibre.android.MapLibre
import timber.log.Timber
import javax.inject.Inject

@HiltAndroidApp
class BrakeBolApp : Application(), Configuration.Provider {
    @Inject lateinit var workerFactory: HiltWorkerFactory
    @Inject lateinit var syncScheduler: SyncScheduler
    @Inject lateinit var okHttp: okhttp3.OkHttpClient

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) Timber.plant(Timber.DebugTree())
        MapLibre.getInstance(this)
        // OSM tile usage policy: map tile requests must identify the app (same User-Agent as Overpass/Open-Meteo calls)
        org.maplibre.android.module.http.HttpRequestUtil.setOkHttpClient(okHttp)
        syncScheduler.schedulePeriodic()
    }
}
