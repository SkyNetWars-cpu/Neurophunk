package com.example

import android.app.Application
import com.example.core.AppContainer
import com.example.service.WorkstationForegroundService

class NexusLocalApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        WorkstationForegroundService.createChannel(this)
        container = AppContainer(this)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        // Auto-protect Snapdragon 865 RAM when system signals low memory
        container.appScope.run {
            container.inferenceManager.requestStop()
        }
    }
}
