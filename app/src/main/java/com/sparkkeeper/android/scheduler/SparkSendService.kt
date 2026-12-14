package com.sparkkeeper.android.scheduler

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.sparkkeeper.android.SparkKeeperApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Short-lived foreground service that wakes up only when executing a manual or scheduled
 * spark run, displays progress, and immediately stops itself when finished.
 */
class SparkSendService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val trigger = intent?.getStringExtra(EXTRA_TRIGGER) ?: "manual"
        val initialNotification = NotificationHelper.buildRunningNotification(this, "正在准备续火花任务…")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NotificationHelper.FOREGROUND_ID,
                initialNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NotificationHelper.FOREGROUND_ID, initialNotification)
        }

        val repo = (application as SparkKeeperApp).repository
        val notifMgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        serviceScope.launch {
            try {
                val summary = repo.executeSparkRun(trigger) { progressText ->
                    notifMgr.notify(
                        NotificationHelper.FOREGROUND_ID,
                        NotificationHelper.buildRunningNotification(this@SparkSendService, progressText),
                    )
                }

                // Reschedule tomorrow's alarm if scheduling is enabled
                val settings = repo.settingsStore.current()
                if (settings.scheduleEnabled) {
                    SparkScheduler.scheduleNext(
                        context = this@SparkSendService,
                        enabled = true,
                        startHour = settings.sendStartHour,
                        lastScheduledRunDate = settings.lastScheduledRunDate,
                    )
                }

                val isAlert = summary.needsRelogin || summary.failed > 0 || summary.uncertain > 0
                val title = when {
                    summary.needsRelogin -> "火花管家 · 登录状态需要重新验证"
                    summary.failed > 0 || summary.uncertain > 0 -> "火花管家 · 今日续火花部分异常"
                    else -> "火花管家 · 续火花完成"
                }
                NotificationHelper.notifyResult(this@SparkSendService, title, summary.toDisplayString(), isAlert = isAlert)
            } finally {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_TRIGGER = "trigger"

        fun start(context: Context, trigger: String) {
            val intent = Intent(context, SparkSendService::class.java).apply {
                putExtra(EXTRA_TRIGGER, trigger)
            }
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
