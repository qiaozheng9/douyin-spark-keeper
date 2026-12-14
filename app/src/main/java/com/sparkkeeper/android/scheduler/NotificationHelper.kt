package com.sparkkeeper.android.scheduler

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.sparkkeeper.android.MainActivity

object NotificationHelper {
    const val CHANNEL_RUNNING = "spark_running_silent"
    const val CHANNEL_RESULT_SILENT = "spark_result_silent"
    const val CHANNEL_ALERT = "spark_alert"
    private const val LEGACY_CHANNEL_RUNNING = "spark_running"
    private const val LEGACY_CHANNEL_RESULT = "spark_result"

    const val FOREGROUND_ID = 1001
    const val RESULT_ID = 1002

    fun ensureChannels(context: Context) {
        val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        // Remove legacy default-importance channels so updated silent settings take effect immediately
        mgr.deleteNotificationChannel(LEGACY_CHANNEL_RUNNING)
        mgr.deleteNotificationChannel(LEGACY_CHANNEL_RESULT)

        val running = NotificationChannel(
            CHANNEL_RUNNING,
            "续火花执行进度（静默）",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "发送期间在通知栏静默显示，不响铃不震动不弹窗，发完自动消失"
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
        }
        val silentResult = NotificationChannel(
            CHANNEL_RESULT_SILENT,
            "续火花完成摘要（静默）",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "每日续火花成功后的静默摘要，不响铃、不震动、不横幅弹窗"
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
        }
        val alert = NotificationChannel(
            CHANNEL_ALERT,
            "登录失效与发送异常提醒",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "仅当抖音登录过期或发送失败需要处理时才提醒"
        }
        mgr.createNotificationChannel(running)
        mgr.createNotificationChannel(silentResult)
        mgr.createNotificationChannel(alert)
    }

    fun buildRunningNotification(context: Context, text: String): Notification {
        ensureChannels(context)
        return NotificationCompat.Builder(context, CHANNEL_RUNNING)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("火花管家 · 正在续火花")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openAppIntent(context))
            .build()
    }

    fun notifyResult(context: Context, title: String, body: String, isAlert: Boolean) {
        ensureChannels(context)
        val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelId = if (isAlert) CHANNEL_ALERT else CHANNEL_RESULT_SILENT
        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(context))
        if (!isAlert) {
            builder.setSilent(true)
        }
        mgr.notify(RESULT_ID, builder.build())
    }

    private fun openAppIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
