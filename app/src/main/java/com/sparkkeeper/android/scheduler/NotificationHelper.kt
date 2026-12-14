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
    const val CHANNEL_RUNNING = "spark_running"
    const val CHANNEL_RESULT = "spark_result"
    const val FOREGROUND_ID = 1001
    const val RESULT_ID = 1002

    fun ensureChannels(context: Context) {
        val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val running = NotificationChannel(
            CHANNEL_RUNNING,
            "续火花执行进度",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "正在发送每日火花问候时显示，完成后自动关闭"
        }
        val result = NotificationChannel(
            CHANNEL_RESULT,
            "续火花结果与掉线提醒",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "每日续火花完成摘要，以及抖音登录失效提醒"
        }
        mgr.createNotificationChannel(running)
        mgr.createNotificationChannel(result)
    }

    fun buildRunningNotification(context: Context, text: String): Notification {
        ensureChannels(context)
        return NotificationCompat.Builder(context, CHANNEL_RUNNING)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("火花管家 · 正在续火花")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent(context))
            .build()
    }

    fun notifyResult(context: Context, title: String, body: String) {
        ensureChannels(context)
        val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notification = NotificationCompat.Builder(context, CHANNEL_RESULT)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(context))
            .build()
        mgr.notify(RESULT_ID, notification)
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
