package com.sparkkeeper.android.scheduler

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.sparkkeeper.android.SparkKeeperApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class SparkAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val app = context.applicationContext as SparkKeeperApp
                val settings = app.repository.settingsStore.current()
                when (action) {
                    SparkScheduler.ACTION_SCHEDULED_SPARK -> {
                        if (settings.scheduleEnabled) {
                            SparkSendService.start(context.applicationContext, "scheduled")
                        }
                    }
                    Intent.ACTION_BOOT_COMPLETED,
                    Intent.ACTION_MY_PACKAGE_REPLACED,
                    Intent.ACTION_TIME_CHANGED,
                    Intent.ACTION_TIMEZONE_CHANGED,
                    -> {
                        if (settings.scheduleEnabled) {
                            SparkScheduler.scheduleNext(
                                context = context.applicationContext,
                                enabled = true,
                                startHour = settings.sendStartHour,
                                minute = settings.sendMinute,
                                lastScheduledRunDate = settings.lastScheduledRunDate,
                            )
                        }
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
