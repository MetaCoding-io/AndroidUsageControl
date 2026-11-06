package com.usagecontrol.service.notification

import com.usagecontrol.core.database.entity.NotificationEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

class DigestMappingTest {

    private val own = "com.usagecontrol"
    private val zone = ZoneId.of("America/New_York")
    private val at = LocalTime.of(20, 0)
    private val hour = 60L * 60 * 1000

    private fun millis(y: Int, mo: Int, d: Int, h: Int, mi: Int = 0) =
        LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun isOwnDigestPost_onlyOwnPackageOnDigestChannel() {
        assertTrue(DigestMapping.isOwnDigestPost(own, DigestMapping.CHANNEL_ID, own))
        assertFalse(DigestMapping.isOwnDigestPost("com.other", DigestMapping.CHANNEL_ID, own))
        assertFalse(DigestMapping.isOwnDigestPost(own, "doorman_lane_1", own))
        assertFalse(DigestMapping.isOwnDigestPost(own, null, own))
    }

    @Test
    fun delayUntilNext_beforeDigestTime_isSameDay() {
        assertEquals(2 * hour, DigestMapping.delayUntilNext(millis(2026, 3, 10, 18), zone, at))
    }

    @Test
    fun delayUntilNext_afterDigestTime_isNextDay() {
        assertEquals(22 * hour, DigestMapping.delayUntilNext(millis(2026, 3, 10, 22), zone, at))
    }

    @Test
    fun delayUntilNext_exactlyAtDigestTime_isFullDay() {
        assertEquals(24 * hour, DigestMapping.delayUntilNext(millis(2026, 3, 10, 20), zone, at))
    }

    @Test
    fun delayUntilNext_acrossSpringForward_isWallClock() {
        // DST starts 2026-03-08 02:00 in New York, so that day is 23 hours long.
        assertEquals(23 * hour, DigestMapping.delayUntilNext(millis(2026, 3, 7, 20), zone, at))
    }

    @Test
    fun toItem_copiesDigestFields() {
        val e = NotificationEntity(
            id = 7, packageName = "com.chat", appName = "Chat", title = "Ann", text = "hi",
            subText = null, category = null, priority = 0, timestamp = 123L, groupKey = null,
            isOngoing = false, userAction = "NONE", actionTimestamp = null, ruleIdIfAutoDismissed = null,
            laneId = 3, mirrorState = "HELD",
        )
        val item = DigestMapping.toItem(e)
        assertEquals(7L, item.id)
        assertEquals("com.chat", item.packageName)
        assertEquals("Chat", item.appName)
        assertEquals("Ann", item.title)
        assertEquals("hi", item.text)
        assertEquals(3L, item.laneId)
        assertEquals("HELD", item.mirrorState)
        assertEquals(123L, item.timestamp)
    }
}
