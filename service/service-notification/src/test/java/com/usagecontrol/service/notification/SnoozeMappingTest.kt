package com.usagecontrol.service.notification

import com.usagecontrol.service.notification.MirrorLifecycle.SourceRemoval
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SnoozeMappingTest {

    @Test
    fun canSnooze_onlyShownMirrors() {
        assertTrue(SnoozeMapping.canSnooze("MIRRORED"))
        assertTrue(SnoozeMapping.canSnooze("RESTORED"))
        assertTrue(SnoozeMapping.canSnooze("DELIVERED"))
        assertFalse(SnoozeMapping.canSnooze("HELD"))
        assertFalse(SnoozeMapping.canSnooze("SNOOZED"))
        assertFalse(SnoozeMapping.canSnooze("DECAYED"))
        assertFalse(SnoozeMapping.canSnooze(null))
    }

    @Test
    fun alarmAt_earliestSnoozeOrNowWhenOverdue() {
        assertNull(SnoozeMapping.alarmAt(null, 1_000))
        assertEquals(5_000L, SnoozeMapping.alarmAt(5_000, 1_000))
        // Overdue after reboot: fire right away.
        assertEquals(1_000L, SnoozeMapping.alarmAt(500, 1_000))
    }

    @Test
    fun alarmAt_afterFireWithRowStillDue_backsOff() {
        assertEquals(1_000L + SnoozeMapping.RETRY_MS, SnoozeMapping.alarmAt(500, 1_000, retryFailed = true))
        assertEquals(9_000_000L, SnoozeMapping.alarmAt(9_000_000, 1_000, retryFailed = true))
    }

    @Test
    fun sourceRemoval_listenerCancelOfSnoozedRow_keepsRowLive() {
        assertEquals(SourceRemoval.KEEP_AS_MIRROR, MirrorLifecycle.sourceRemoval("LISTENER_CANCEL", "SNOOZED"))
        assertEquals(SourceRemoval.RECORD_REMOVED, MirrorLifecycle.sourceRemoval("CANCEL", "SNOOZED"))
    }

    @Test
    fun actionRequestCode_distinctPerMirrorAndFromAlarm() {
        val a = SnoozeMapping.actionRequestCode(MirrorMapping.mirrorIdFor("k1"))
        val b = SnoozeMapping.actionRequestCode(MirrorMapping.mirrorIdFor("k2"))
        assertNotEquals(a, b)
        assertNotEquals(SnoozeMapping.ALARM_REQUEST_CODE, a)
    }
}
