package com.sparkkeeper.android.scheduler

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

object SparkScheduler {
    const val ACTION_SCHEDULED_SPARK = "com.sparkkeeper.android.ACTION_SCHEDULED_SPARK"
    val BEIJING_ZONE: ZoneId = ZoneId.of("Asia/Shanghai")
    private const val REQUEST_CODE = 202604

    fun todayBeijing(now: Instant = Instant.now()): String =
        LocalDate.ofInstant(now, BEIJING_ZONE).toString()

    /**
     * Compute the exact next trigger timestamp (epoch millis) in Beijing time for `hour:minute:00`.
     * If today's target minute has not passed yet and today's scheduled run has not completed,
     * schedules for today at `hour:minute:00`; otherwise schedules for tomorrow at `hour:minute:00`.
     */
    fun computeNextTriggerMillis(
        startHour: Int,
        minute: Int,
        lastScheduledRunDate: String,
        now: Instant = Instant.now(),
    ): Long {
        val h = startHour.coerceIn(0, 23)
        val m = minute.coerceIn(0, 59)
        val zonedNow = now.atZone(BEIJING_ZONE)
        val today = zonedNow.toLocalDate()
        val todayStr = today.toString()

        val todayTarget: ZonedDateTime = today.atTime(h, m, 0).atZone(BEIJING_ZONE)
        val target = if (lastScheduledRunDate != todayStr && zonedNow.isBefore(todayTarget)) {
            todayTarget
        } else {
            today.plusDays(1).atTime(h, m, 0).atZone(BEIJING_ZONE)
        }
        return target.toInstant().toEpochMilli()
    }

    fun canScheduleExact(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return alarmManager.canScheduleExactAlarms()
    }

    fun scheduleNext(
        context: Context,
        enabled: Boolean,
        startHour: Int,
        minute: Int,
        lastScheduledRunDate: String,
    ): Long? {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pendingIntent = buildPendingIntent(context)
        alarmManager.cancel(pendingIntent)
        if (!enabled) return null

        val triggerAtMillis = computeNextTriggerMillis(startHour, minute, lastScheduledRunDate)
        if (canScheduleExact(context)) {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
        } else {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
        }
        return triggerAtMillis
    }

    fun cancel(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarmManager.cancel(buildPendingIntent(context))
    }

    private fun buildPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, SparkAlarmReceiver::class.java).apply {
            action = ACTION_SCHEDULED_SPARK
        }
        return PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
