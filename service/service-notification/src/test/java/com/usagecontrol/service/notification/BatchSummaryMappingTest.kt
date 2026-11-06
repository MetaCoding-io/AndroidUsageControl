package com.usagecontrol.service.notification

import com.usagecontrol.core.model.DefaultLanes
import com.usagecontrol.core.model.LanePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchSummaryMappingTest {

    private val min = 60_000L
    private val due = 1_000_000_000L

    private fun item(app: String, title: String? = "t", text: String? = "x") = HeldItem(app, title, text)

    // -- summary content --

    @Test
    fun build_emptyHeld_isNull() {
        assertNull(BatchSummaryMapping.build(3L, "Batched", emptyList()))
    }

    @Test
    fun build_countsAllItemsAndOffersThreeActionsInOrder() {
        val s = BatchSummaryMapping.build(3L, "Batched", listOf(item("Mail"), item("Shop")))!!
        assertEquals("Batched · 2 held", s.title)
        assertEquals("From Mail, Shop", s.text)
        assertEquals(2, s.count)
        assertEquals(listOf(BatchAction.OPEN, BatchAction.DELIVER_ALL, BatchAction.KEEP_HOLDING), s.actions)
        assertEquals(listOf("Open", "Deliver all", "Keep holding"), s.actions.map { it.label })
        assertEquals("doorman://batch/3", s.deepLink)
        assertNull("everything fits: no +N more", s.summaryText)
    }

    @Test
    fun build_overMaxLines_capsLinesAndAddsMore() {
        val items = (1..8).map { item("App$it", "T$it", null) }
        val s = BatchSummaryMapping.build(3L, "Batched", items)!!
        assertEquals(BatchSummaryMapping.MAX_LINES, s.lines.size)
        assertEquals("App1: T1", s.lines.first())
        assertEquals("+3 more", s.summaryText)
        assertEquals("Batched · 8 held", s.title)
    }

    @Test
    fun build_manyApps_namesThreeDistinctPlusRest() {
        val items = listOf("A", "B", "A", "C", "D", "E").map { item(it) }
        assertEquals("From A, B, C +2", BatchSummaryMapping.build(3L, "B", items)!!.text)
    }

    @Test
    fun lineFor_blankOrMissingParts_areSkipped() {
        assertEquals("Mail", BatchSummaryMapping.lineFor(item("Mail", null, null)))
        assertEquals("Mail", BatchSummaryMapping.lineFor(item("Mail", "  ", "")))
        assertEquals("Mail: Bob", BatchSummaryMapping.lineFor(item("Mail", "Bob", null)))
        assertEquals("Mail: hi there", BatchSummaryMapping.lineFor(item("Mail", null, " hi\n\tthere ")))
        assertEquals("Mail: Bob — hi", BatchSummaryMapping.lineFor(item("Mail", "Bob", "hi")))
    }

    @Test
    fun lineFor_longText_isTruncatedWithEllipsis() {
        val line = BatchSummaryMapping.lineFor(item("Mail", "Bob", "x".repeat(500)))
        assertEquals(80, line.length)
        assertTrue(line.endsWith("…"))
    }

    // -- ids, channels, links --

    @Test
    fun summaryIds_areDisjointFromMirrorAndLaneSummaryRanges() {
        val id = BatchSummaryMapping.summaryIdFor(3L)
        assertFalse(MirrorMapping.isMirrorId(id))
        assertNotEquals(MirrorMapping.summaryIdFor(3L), id)
        assertNotEquals(BatchSummaryMapping.summaryIdFor(4L), id)
    }

    @Test
    fun requestCodes_distinctPerLaneAndAction() {
        val codes = listOf(3L, 4L).flatMap { lane ->
            BatchAction.entries.map { BatchSummaryMapping.requestCode(lane, it) } + BatchSummaryMapping.alarmRequestCode(lane)
        }
        assertEquals(codes.size, codes.toSet().size)
    }

    @Test
    fun batchChannel_roundTripsAndRejectsLookalikes() {
        assertEquals("doorman_batch_3", BatchSummaryMapping.channelIdFor(3L))
        assertEquals(3L, BatchSummaryMapping.laneIdFromChannel("doorman_batch_3"))
        assertFalse(BatchSummaryMapping.isBatchChannel("doorman_batch_x"))
        assertFalse(BatchSummaryMapping.isBatchChannel("doorman_batch_0"))
        assertFalse(BatchSummaryMapping.isBatchChannel("doorman_lane_3"))
        assertFalse(BatchSummaryMapping.isBatchChannel(null))
    }

    @Test
    fun deepLink_parsesLaneIdAndRejectsMalformed() {
        assertEquals(7L, BatchSummaryMapping.laneIdFromDeepLink(BatchSummaryMapping.deepLinkFor(7L)))
        assertEquals(7L, BatchSummaryMapping.laneIdFromDeepLink("doorman://batch/7/"))
        assertNull(BatchSummaryMapping.laneIdFromDeepLink("doorman://batch/abc"))
        assertNull(BatchSummaryMapping.laneIdFromDeepLink("doorman://batch/-1"))
        assertNull(BatchSummaryMapping.laneIdFromDeepLink("doorman://screener?pkg=x"))
        assertNull(BatchSummaryMapping.laneIdFromDeepLink(null))
    }

    @Test
    fun actionFromIntent_unknownIsNull() {
        assertEquals(BatchAction.DELIVER_ALL, BatchAction.fromIntentAction(BatchAction.DELIVER_ALL.intentAction))
        assertNull(BatchAction.fromIntentAction("com.usagecontrol.action.OTHER"))
        assertNull(BatchAction.fromIntentAction(null))
    }

    @Test
    fun staleBatchChannels_keepsOnlyBatchedLanes() {
        val lanes = DefaultLanes.all
        val existing = listOf("doorman_batch_${DefaultLanes.BATCHED_ID}", "doorman_batch_${DefaultLanes.QUIET_ID}",
            "doorman_batch_999", "doorman_lane_4", "other")
        assertEquals(
            listOf("doorman_batch_${DefaultLanes.QUIET_ID}", "doorman_batch_999"),
            BatchSummaryMapping.staleBatchChannels(existing, lanes),
        )
        assertTrue(BatchSummaryMapping.batchedLanes(lanes).all { it.policy == LanePolicy.Batched })
    }

    // -- alarm tick and arming --

    @Test
    fun tick_beforeDue_reArmsForDue() {
        assertEquals(TickOutcome.NotDue(due), BatchSummaryMapping.tickOutcome(due, due - 1, screenInteractive = true))
    }

    @Test
    fun tick_dueWithScreenOff_deliversAsBreakpoint() {
        val o = BatchSummaryMapping.tickOutcome(due, due, screenInteractive = false)
        assertEquals(TickOutcome.Deliver("breakpoint-screen-off"), o)
    }

    @Test
    fun tick_dueWithScreenOn_defersToMaxDelayDeadline() {
        val o = BatchSummaryMapping.tickOutcome(due, due, screenInteractive = true, maxDelayMinutes = 30)
        assertEquals(TickOutcome.Defer(due + 30 * min, "deferred-awaiting-breakpoint"), o)
    }

    @Test
    fun tick_atMaxDelay_deliversEvenWithScreenOn() {
        val o = BatchSummaryMapping.tickOutcome(due, due + 30 * min, screenInteractive = true, maxDelayMinutes = 30)
        assertEquals(TickOutcome.Deliver("max-delay"), o)
    }

    @Test
    fun tick_zeroMaxDelay_deliversAtBatchTime() {
        assertEquals(TickOutcome.Deliver("batch-due"), BatchSummaryMapping.tickOutcome(due, due, true, maxDelayMinutes = 0))
    }

    @Test
    fun alarmAt_nothingHeld_isNull() {
        assertNull(BatchSummaryMapping.alarmAt(null, due))
    }

    @Test
    fun alarmAt_futureBatch_isTheBatchTime() {
        assertEquals(due, BatchSummaryMapping.alarmAt(due, due - 10 * min))
    }

    @Test
    fun alarmAt_dueBatch_keepsMaxDelayDeadlineNotNextBatch() {
        // A new hold while a due batch awaits a breakpoint must not push the deadline out.
        assertEquals(due + 30 * min, BatchSummaryMapping.alarmAt(due, due + 5 * min, maxDelayMinutes = 30))
    }

    @Test
    fun alarmAt_pastDeadline_firesNowNotInThePast() {
        val now = due + 90 * min
        assertEquals(now, BatchSummaryMapping.alarmAt(due, now, maxDelayMinutes = 30))
    }
}
