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
import kotlin.math.abs

object SparkScheduler {
    const val ACTION_SCHEDULED_SPARK = "com.sparkkeeper.android.ACTION_SCHEDULED_SPARK"
    val BEIJING_ZONE: ZoneId = ZoneId.of("Asia/Shanghai")
    private const val REQUEST_CODE = 202604

    fun todayBeijing(now: Instant = Instant.now()): String =
        LocalDate.ofInstant(now, BEIJING_ZONE).toString()

    /**
     * Compute the next trigger timestamp (epoch millis) in Beijing time for the chosen
     * 1-hour window `[startHour:00, startHour:59]`.
     * Uses a deterministic minute offset inside the hour (5..45) per day so users
     * do not all fire simultaneously on the exact top of the hour.
     */
    fun computeNextTriggerMillis(
        startHour: Int,
        lastScheduledRunDate: String,
        now: Instant = Instant.now(),
    ): Long {
        val hour = startHour.coerceIn(0, 23)
        val zonedNow = now.atZone(BEIJING_ZONE)
        val today = zonedNow.toLocalDate()
        val todayStr = today.toString()

        val todayWindowStart = today.atTime(hour, 0).atZone(BEIJING_ZONE)
        val todayWindowEnd = todayWindowStart.plusHours(1)

        val candidateDate = when {
            lastScheduledRunDate == todayStr -> today.plusDays(1)
            zonedNow.isBefore(todayWindowStart) -> today
            zonedNow.isBefore(todayWindowEnd) -> {
                // Already inside today's window and hasn't run yet: schedule shortly (2 minutes from now, capped before window end)
                val soon = zonedNow.plusMinutes(2)
                return if (soon.isBefore(todayWindowEnd.minusMinutes(1))) {
                    soon.toInstant().toEpochMilli()
                } else {
                    zonedNow.plusSeconds(30).toInstant().toEpochMilli()
                }
            }
            else -> today.plusDays(1)
        }

        val minuteOffset = 5 + (abs(candidateDate.toString().hashCode()) % 41) // 5..45
        val target: ZonedDateTime = candidateDate.atTime(hour, minuteOffset).atZone(BEIJING_ZONE)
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
        lastScheduledRunDate: String,
    ): Long? {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pendingIntent = buildPendingIntent(context)
        alarmManager.cancel(pendingIntent)
        if (!enabled) return null

        val triggerAtMillis = computeNextTriggerMillis(startHour, lastScheduledRunDate)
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
