package com.usagecontrol.service.notification

import android.app.Notification
import com.usagecontrol.core.model.DefaultLanes
import com.usagecontrol.core.model.Lane
import com.usagecontrol.core.model.LanePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MirrorMappingTest {

    @Test
    fun mirrorId_isStablePerKeyAndInRange() {
        val a = MirrorMapping.mirrorIdFor("0|com.whatsapp|1|null|10123")
        assertEquals(a, MirrorMapping.mirrorIdFor("0|com.whatsapp|1|null|10123"))
        assertNotEquals(a, MirrorMapping.mirrorIdFor("0|com.whatsapp|2|null|10123"))
        assertTrue(MirrorMapping.isMirrorId(a))
    }

    @Test
    fun mirrorId_negativeHashStaysInRange() {
        // "polygenelubricants".hashCode() == Int.MIN_VALUE
        val id = MirrorMapping.mirrorIdFor("polygenelubricants")
        assertTrue(id >= MirrorMapping.MIRROR_ID_BASE)
        assertTrue(MirrorMapping.isMirrorId(id))
    }

    @Test
    fun mirrorIds_doNotCollideWithScreenerOrSummaryRange() {
        val screener = ScreenerMapping.notificationIdFor(
            ScreenerTarget(com.usagecontrol.core.model.RouteKind.APP, "com.example", ""),
        )
        assertFalse(MirrorMapping.isMirrorId(screener))
        assertFalse(MirrorMapping.isMirrorId(MirrorMapping.summaryIdFor(DefaultLanes.QUIET_ID)))
        assertFalse(MirrorMapping.isMirrorId(0))
    }

    @Test
    fun channelIds_roundTripLaneId() {
        assertEquals("doorman_lane_4", MirrorMapping.channelIdFor(4))
        assertEquals("doorman_lane_4", MirrorMapping.groupKeyFor(4))
        assertEquals(4L, MirrorMapping.laneIdFromChannel("doorman_lane_4"))
        assertTrue(MirrorMapping.isMirrorChannel("doorman_lane_4"))
    }

    @Test
    fun laneIdFromChannel_rejectsForeignAndMalformed() {
        assertNull(MirrorMapping.laneIdFromChannel(null))
        assertNull(MirrorMapping.laneIdFromChannel("screener"))
        assertNull(MirrorMapping.laneIdFromChannel("doorman_lane_"))
        assertNull(MirrorMapping.laneIdFromChannel("doorman_lane_abc"))
        assertNull(MirrorMapping.laneIdFromChannel("doorman_lane_0"))
        assertNull(MirrorMapping.laneIdFromChannel("doorman_lane_-3"))
        assertFalse(MirrorMapping.isMirrorChannel("screener"))
        assertFalse(MirrorMapping.isMirrorChannel("doorman_lane_x"))
    }

    @Test
    fun channelImportance_onlyMirroredPoliciesGetLowChannel() {
        assertEquals(MirrorMapping.IMPORTANCE_LOW, MirrorMapping.channelImportance(LanePolicy.Quiet))
        assertEquals(MirrorMapping.IMPORTANCE_LOW, MirrorMapping.channelImportance(LanePolicy.Digest))
        assertEquals(MirrorMapping.IMPORTANCE_LOW, MirrorMapping.channelImportance(LanePolicy.Batched))
        assertNull(MirrorMapping.channelImportance(LanePolicy.Instant))
        assertNull(MirrorMapping.channelImportance(LanePolicy.Blocked))
    }

    @Test
    fun mirroredLanes_defaultsAreBatchedQuietDigest() {
        assertEquals(
            listOf(DefaultLanes.BATCHED_ID, DefaultLanes.QUIET_ID, DefaultLanes.DIGEST_ID),
            MirrorMapping.mirroredLanes(DefaultLanes.all.shuffled()).map { it.id },
        )
    }

    @Test
    fun staleChannels_dropsRemovedOrRepolicedLanesOnly() {
        val lanes = listOf(
            Lane(4, "Quiet", 0, LanePolicy.Quiet, 0),
            Lane(7, "Was quiet", 0, LanePolicy.Instant, 0),
        )
        val stale = MirrorMapping.staleChannels(
            listOf("doorman_lane_4", "doorman_lane_7", "doorman_lane_9", "screener"),
            lanes,
        )
        assertEquals(listOf("doorman_lane_7", "doorman_lane_9"), stale)
    }

    @Test
    fun subText_isAppLabelWithDistinctOriginalSubText() {
        assertEquals("WhatsApp", MirrorMapping.subTextFor("WhatsApp", null))
        assertEquals("WhatsApp", MirrorMapping.subTextFor("WhatsApp", "  "))
        assertEquals("WhatsApp", MirrorMapping.subTextFor("WhatsApp", "WhatsApp"))
        assertEquals("Gmail · me@x.com", MirrorMapping.subTextFor("Gmail", "me@x.com"))
    }

    @Test
    fun extrasToCopy_keepsAllowListOnlyInOrder() {
        val keys = setOf(
            "com.whatsapp.private",
            Notification.EXTRA_TEXT,
            Notification.EXTRA_TITLE,
            Notification.EXTRA_MEDIA_SESSION,
            Notification.EXTRA_MESSAGES,
            "android.appInfo",
        )
        assertEquals(
            listOf(Notification.EXTRA_TITLE, Notification.EXTRA_TEXT, Notification.EXTRA_MESSAGES),
            MirrorMapping.extrasToCopy(keys),
        )
        assertTrue(MirrorMapping.extrasToCopy(emptySet()).isEmpty())
    }

    @Test
    fun replyAction_prefersSemanticReply() {
        val actions = listOf(
            MirrorMapping.ActionInfo(0, emptyList(), Notification.Action.SEMANTIC_ACTION_MARK_AS_READ),
            MirrorMapping.ActionInfo(1, listOf("quick"), Notification.Action.SEMANTIC_ACTION_NONE),
            MirrorMapping.ActionInfo(2, listOf("reply_text"), Notification.Action.SEMANTIC_ACTION_REPLY),
        )
        assertEquals(2, MirrorMapping.replyAction(actions)?.index)
    }

    @Test
    fun replyAction_fallsBackToFirstRemoteInput() {
        val actions = listOf(
            MirrorMapping.ActionInfo(0, emptyList(), Notification.Action.SEMANTIC_ACTION_REPLY),
            MirrorMapping.ActionInfo(3, listOf("k"), Notification.Action.SEMANTIC_ACTION_NONE),
        )
        assertEquals(3, MirrorMapping.replyAction(actions)?.index)
    }

    @Test
    fun replyAction_nullWithoutRemoteInput() {
        assertNull(MirrorMapping.replyAction(emptyList()))
        assertNull(
            MirrorMapping.replyAction(
                listOf(MirrorMapping.ActionInfo(0, emptyList(), Notification.Action.SEMANTIC_ACTION_REPLY)),
            ),
        )
    }

    @Test
    fun replyRequestCode_distinctPerAction() {
        val id = MirrorMapping.mirrorIdFor("k")
        assertNotEquals(MirrorMapping.replyRequestCode(id, 0), MirrorMapping.replyRequestCode(id, 1))
    }
}
