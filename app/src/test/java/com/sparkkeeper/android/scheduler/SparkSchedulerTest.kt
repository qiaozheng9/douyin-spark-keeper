package com.sparkkeeper.android.scheduler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZonedDateTime

class SparkSchedulerTest {
    @Test
    fun schedulesSameDayWhenBeforeWindow() {
        // 2026-06-15 18:00 Beijing -> window 21:00..22:00 same day
        val now = ZonedDateTime.of(2026, 6, 15, 18, 0, 0, 0, SparkScheduler.BEIJING_ZONE).toInstant()
        val next = SparkScheduler.computeNextTriggerMillis(startHour = 21, lastScheduledRunDate = "", now = now)
        val zonedNext = Instant.ofEpochMilli(next).atZone(SparkScheduler.BEIJING_ZONE)
        assertEquals(2026, zonedNext.year)
        assertEquals(6, zonedNext.monthValue)
        assertEquals(15, zonedNext.dayOfMonth)
        assertEquals(21, zonedNext.hour)
        assertTrue(zonedNext.minute in 5..45)
    }

    @Test
    fun schedulesNextDayWhenAlreadyRanToday() {
        val now = ZonedDateTime.of(2026, 6, 15, 21, 10, 0, 0, SparkScheduler.BEIJING_ZONE).toInstant()
        val next = SparkScheduler.computeNextTriggerMillis(
            startHour = 21,
            lastScheduledRunDate = "2026-06-15",
            now = now,
        )
        val zonedNext = Instant.ofEpochMilli(next).atZone(SparkScheduler.BEIJING_ZONE)
        assertEquals(16, zonedNext.dayOfMonth)
        assertEquals(21, zonedNext.hour)
    }

    @Test
    fun schedulesShortlyWhenInsideWindowAndNotYetRun() {
        val now = ZonedDateTime.of(2026, 6, 15, 21, 20, 0, 0, SparkScheduler.BEIJING_ZONE).toInstant()
        val next = SparkScheduler.computeNextTriggerMillis(startHour = 21, lastScheduledRunDate = "", now = now)
        val diffSec = (next - now.toEpochMilli()) / 1000L
        assertTrue("Expected trigger within ~2 minutes, got ${diffSec}s", diffSec in 30L..180L)
    }

    @Test
    fun schedulesNextDayWhenWindowPassed() {
        val now = ZonedDateTime.of(2026, 6, 15, 22, 5, 0, 0, SparkScheduler.BEIJING_ZONE).toInstant()
        val next = SparkScheduler.computeNextTriggerMillis(startHour = 21, lastScheduledRunDate = "", now = now)
        val zonedNext = Instant.ofEpochMilli(next).atZone(SparkScheduler.BEIJING_ZONE)
        assertEquals(16, zonedNext.dayOfMonth)
        assertEquals(21, zonedNext.hour)
    }
}
