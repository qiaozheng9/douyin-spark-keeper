package com.sparkkeeper.android

import android.app.Application
import com.sparkkeeper.android.data.SparkRepository
import com.sparkkeeper.android.scheduler.NotificationHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class SparkKeeperApp : Application() {
    lateinit var repository: SparkRepository
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        NotificationHelper.ensureChannels(this)
        repository = SparkRepository(this)
        appScope.launch {
            repository.initialize()
        }
    }
}
