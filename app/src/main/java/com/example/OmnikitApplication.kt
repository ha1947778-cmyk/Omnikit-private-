package com.example

import android.app.Application
import com.example.di.OmnikitContainer
import com.example.features.downloader.YtDlpEngine

class OmnikitApplication : Application() {
    lateinit var container: OmnikitContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = OmnikitContainer(applicationContext)
        YtDlpEngine.initializeAsync(applicationContext)
    }
}
