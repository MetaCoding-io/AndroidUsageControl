package com.usagecontrol.service.notification

import com.usagecontrol.core.model.DefaultLanes
import com.usagecontrol.core.model.Lane
import com.usagecontrol.core.model.LanePolicy
import com.usagecontrol.service.notification.MirrorLifecycle.SourceRemoval
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MirrorLifecycleTest {

    private val own = "com.usagecontrol"

    @Test
    fun sourceRemoval_listenerCancelOfShownMirror_keepsRowLive() {
        assertEquals(SourceRemoval.KEEP_AS_MIRROR, MirrorLifecycle.sourceRemoval("LISTENER_CANCEL", "MIRRORED"))
        assertEquals(SourceRemoval.KEEP_AS_MIRROR, MirrorLifecycle.sourceRemoval("LISTENER_CANCEL_ALL", "RESTORED"))
    }

    @Test
    fun sourceRemoval_listenerCancelOfBlocked_recordsBlocked() {
        assertEquals(SourceRemoval.RECORD_BLOCKED, MirrorLifecycle.sourceRemoval("LISTENER_CANCEL", "BLOCKED"))
    }

    @Test
    fun sourceRemoval_userOrAppRemovalOfMirroredRow_isRecorded() {
        // Only Doorman's own listener cancel is special; a race with a user/app cancel is a normal removal.
        assertEquals(SourceRemoval.RECORD_REMOVED, MirrorLifecycle.sourceRemoval("CANCEL", "MIRRORED"))
        assertEquals(SourceRemoval.RECORD_REMOVED, MirrorLifecycle.sourceRemoval("APP_CANCEL", "BLOCKED"))
    }

    @Test
    fun sourceRemoval_listenerCancelWithoutMirrorState_isRecorded() {
        // Rule auto-dismiss and Now archive cancel through the listener too.
        assertEquals(SourceRemoval.RECORD_REMOVED, MirrorLifecycle.sourceRemoval("LISTENER_CANCEL", null))
        assertEquals(SourceRemoval.RECORD_REMOVED, MirrorLifecycle.sourceRemoval("LISTENER_CANCEL", "DECAYED"))
        assertEquals(SourceRemoval.RECORD_REMOVED, MirrorLifecycle.sourceRemoval("LISTENER_CANCEL", "garbage"))
    }

    @Test
    fun ownMirrorPost_onlyOwnPackageOnLaneChannel() {
        assertTrue(MirrorLifecycle.isOwnMirrorPost(own, "doorman_lane_4", own))
        assertFalse("other app on a lookalike channel", MirrorLifecycle.isOwnMirrorPost("com.evil", "doorman_lane_4", own))
        assertFalse("own non-mirror channel", MirrorLifecycle.isOwnMirrorPost(own, "doorman_screener", own))
        assertFalse(MirrorLifecycle.isOwnMirrorPost(own, null, own))
        assertFalse("malformed lane id", MirrorLifecycle.isOwnMirrorPost(own, "doorman_lane_x", own))
    }

    @Test
    fun isOwnMirrorPost_batchSummaryChannel_isOwn() {
        assertTrue(MirrorLifecycle.isOwnMirrorPost(own, "doorman_batch_3", own))
        assertFalse("other app on a lookalike batch channel", MirrorLifecycle.isOwnMirrorPost("com.evil", "doorman_batch_3", own))
        assertFalse(MirrorLifecycle.isOwnMirrorPost(own, "doorman_batch_", own))
    }

    @Test
    fun sourceRemoval_listenerCancelOfHeldRow_keepsRowLive() {
        // Doorman cancelled the original to hold it for a batch: not a dismissal.
        assertEquals(SourceRemoval.KEEP_AS_MIRROR, MirrorLifecycle.sourceRemoval("LISTENER_CANCEL", "HELD"))
        assertEquals(SourceRemoval.RECORD_REMOVED, MirrorLifecycle.sourceRemoval("APP_CANCEL", "HELD"))
    }

    @Test
    fun userMirrorRemoval_onlyUserReasonsOnMirrorIds() {
        val mirrorId = MirrorMapping.mirrorIdFor("0|com.app|1|null|10001")
        assertTrue(MirrorLifecycle.isUserMirrorRemoval(mirrorId, "CANCEL"))
        assertTrue(MirrorLifecycle.isUserMirrorRemoval(mirrorId, "CLICK"))
        assertTrue(MirrorLifecycle.isUserMirrorRemoval(mirrorId, "CANCEL_ALL"))
        assertFalse("Doorman's own cancel (decay)", MirrorLifecycle.isUserMirrorRemoval(mirrorId, "APP_CANCEL"))
        assertFalse("lane summary", MirrorLifecycle.isUserMirrorRemoval(MirrorMapping.summaryIdFor(4), "CANCEL"))
    }

    @Test
    fun restoreLane_prefersOwnMirrorableLane() {
        val lane = MirrorLifecycle.restoreLane(DefaultLanes.DIGEST_ID, DefaultLanes.all)
        assertEquals(DefaultLanes.DIGEST_ID, lane?.id)
    }

    @Test
    fun restoreLane_blockedInstantOrMissingFallsBackToQuiet() {
        assertEquals(DefaultLanes.QUIET_ID, MirrorLifecycle.restoreLane(DefaultLanes.BLOCKED_ID, DefaultLanes.all)?.id)
        assertEquals(DefaultLanes.QUIET_ID, MirrorLifecycle.restoreLane(DefaultLanes.INSTANT_ID, DefaultLanes.all)?.id)
        assertEquals(DefaultLanes.QUIET_ID, MirrorLifecycle.restoreLane(null, DefaultLanes.all)?.id)
        assertEquals(DefaultLanes.QUIET_ID, MirrorLifecycle.restoreLane(999L, DefaultLanes.all)?.id)
    }

    @Test
    fun restoreLane_noQuietLaneUsesAnyMirrorable_noneGivesNull() {
        val batched = Lane(10, "B", 0, LanePolicy.Batched, 0, sortOrder = 2)
        val instant = Lane(11, "I", 0, LanePolicy.Instant, 0, sortOrder = 0)
        assertEquals(10L, MirrorLifecycle.restoreLane(null, listOf(instant, batched))?.id)
        assertNull(MirrorLifecycle.restoreLane(null, listOf(instant)))
        assertNull(MirrorLifecycle.restoreLane(null, emptyList()))
    }

    @Test
    fun decayDelay_clampsPastDueToZero() {
        assertEquals(5_000L, MirrorLifecycle.decayDelayMs(15_000L, 10_000L))
        assertEquals(0L, MirrorLifecycle.decayDelayMs(1_000L, 10_000L))
        assertNull(MirrorLifecycle.decayDelayMs(null, 10_000L))
    }
}
