package com.sparkkeeper.android.scheduler

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZonedDateTime

class SparkSchedulerTest {
    @Test
    fun schedulesExactMinuteSameDayWhenInFuture() {
        val now = ZonedDateTime.of(2026, 6, 15, 15, 2, 10, 0, SparkScheduler.BEIJING_ZONE).toInstant()
        val next = SparkScheduler.computeNextTriggerMillis(
            startHour = 15,
            minute = 5,
            lastScheduledRunDate = "",
            now = now,
        )
        val zonedNext = Instant.ofEpochMilli(next).atZone(SparkScheduler.BEIJING_ZONE)
        assertEquals(2026, zonedNext.year)
        assertEquals(6, zonedNext.monthValue)
        assertEquals(15, zonedNext.dayOfMonth)
        assertEquals(15, zonedNext.hour)
        assertEquals(5, zonedNext.minute)
        assertEquals(0, zonedNext.second)
    }

    @Test
    fun schedulesNextDayWhenAlreadyRanToday() {
        val now = ZonedDateTime.of(2026, 6, 15, 15, 2, 0, 0, SparkScheduler.BEIJING_ZONE).toInstant()
        val next = SparkScheduler.computeNextTriggerMillis(
            startHour = 15,
            minute = 5,
            lastScheduledRunDate = "2026-06-15",
            now = now,
        )
        val zonedNext = Instant.ofEpochMilli(next).atZone(SparkScheduler.BEIJING_ZONE)
        assertEquals(16, zonedNext.dayOfMonth)
        assertEquals(15, zonedNext.hour)
        assertEquals(5, zonedNext.minute)
    }

    @Test
    fun schedulesNextDayWhenExactMinuteAlreadyPassed() {
        val now = ZonedDateTime.of(2026, 6, 15, 15, 5, 1, 0, SparkScheduler.BEIJING_ZONE).toInstant()
        val next = SparkScheduler.computeNextTriggerMillis(
            startHour = 15,
            minute = 5,
            lastScheduledRunDate = "",
            now = now,
        )
        val zonedNext = Instant.ofEpochMilli(next).atZone(SparkScheduler.BEIJING_ZONE)
        assertEquals(16, zonedNext.dayOfMonth)
        assertEquals(15, zonedNext.hour)
        assertEquals(5, zonedNext.minute)
    }
}
