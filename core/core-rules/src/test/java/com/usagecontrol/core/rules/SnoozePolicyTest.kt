package com.usagecontrol.core.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class SnoozePolicyTest {

    private val zone = ZoneId.of("Europe/London")

    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int = 0): Long =
        LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    @Test fun oneHourIsSixtyMinutesAhead() {
        val now = at(2026, 11, 6, 10, 15)
        assertEquals(now + 3_600_000L, SnoozePolicy.presetAt(SnoozePreset.ONE_HOUR, now, zone))
    }

    @Test fun thisEveningIsSixToday() {
        val now = at(2026, 11, 6, 10)
        assertEquals(at(2026, 11, 6, 18), SnoozePolicy.presetAt(SnoozePreset.THIS_EVENING, now, zone))
        assertEquals("This evening", SnoozePolicy.presetLabel(SnoozePreset.THIS_EVENING, now, zone))
    }

    @Test fun thisEveningAfterSixRollsToTomorrow() {
        val now = at(2026, 11, 6, 19, 30)
        assertEquals(at(2026, 11, 7, 18), SnoozePolicy.presetAt(SnoozePreset.THIS_EVENING, now, zone))
        assertEquals("Tomorrow evening", SnoozePolicy.presetLabel(SnoozePreset.THIS_EVENING, now, zone))
    }

    @Test fun exactlySixIsNotThisEvening() {
        val now = at(2026, 11, 6, 18)
        assertEquals(at(2026, 11, 7, 18), SnoozePolicy.presetAt(SnoozePreset.THIS_EVENING, now, zone))
    }

    @Test fun tomorrowMorningIsEightTomorrowEvenJustAfterMidnight() {
        assertEquals(at(2026, 11, 7, 8), SnoozePolicy.presetAt(SnoozePreset.TOMORROW_MORNING, at(2026, 11, 6, 23, 50), zone))
        assertEquals(at(2026, 11, 8, 8), SnoozePolicy.presetAt(SnoozePreset.TOMORROW_MORNING, at(2026, 11, 7, 0, 10), zone))
    }

    @Test fun customTimeLaterTodayOrTomorrow() {
        val now = at(2026, 11, 6, 14, 30)
        assertEquals(at(2026, 11, 6, 14, 32), SnoozePolicy.customAt(14, 32, now, zone))
        assertEquals(at(2026, 11, 7, 14, 30), SnoozePolicy.customAt(14, 30, now, zone))
        assertEquals(at(2026, 11, 7, 9, 0), SnoozePolicy.customAt(9, 0, now, zone))
    }

    @Test fun customTimeAcrossDstUsesWallClock() {
        // 2027-03-28 01:00 GMT -> 02:00 BST in London.
        val now = at(2027, 3, 27, 22)
        assertEquals(at(2027, 3, 28, 8), SnoozePolicy.customAt(8, 0, now, zone))
    }

    @Test(expected = IllegalArgumentException::class)
    fun customTimeRejectsBadHour() {
        SnoozePolicy.customAt(24, 0, 0L, zone)
    }

    @Test fun validityWindow() {
        val now = 1_000_000L
        assertFalse(SnoozePolicy.isValid(now, now))
        assertFalse(SnoozePolicy.isValid(now + 10_000, now))
        assertTrue(SnoozePolicy.isValid(now + 120_000, now))
        assertTrue(SnoozePolicy.isValid(now + SnoozePolicy.MAX_SNOOZE_MS, now))
        assertFalse(SnoozePolicy.isValid(now + SnoozePolicy.MAX_SNOOZE_MS + 1, now))
    }

    @Test fun alarmAtIsNeverInThePast() {
        assertNull(SnoozePolicy.alarmAt(null, 100))
        assertEquals(500L, SnoozePolicy.alarmAt(500, 100))
        assertEquals(100L, SnoozePolicy.alarmAt(50, 100))
    }

    @Test fun dueFiltersBySnoozeTime() {
        val rows = listOf(1L to 90L, 2L to 100L, 3L to 101L, 4L to null)
        assertEquals(listOf(1L, 2L), SnoozePolicy.due(rows, 100) { it.second }.map { it.first })
    }
}
