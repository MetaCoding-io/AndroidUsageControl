package com.usagecontrol.core.rules

import com.usagecontrol.core.model.DefaultLanes
import com.usagecontrol.core.model.LanePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

class BatchSchedulePolicyTest {

    private val utc = ZoneOffset.UTC
    private val ny = ZoneId.of("America/New_York")
    private val batched = DefaultLanes.all.first { it.id == DefaultLanes.BATCHED_ID }

    private fun t(h: Int, m: Int = 0) = LocalTime.of(h, m)
    private fun at(h: Int, m: Int = 0, day: Int = 5, zone: ZoneId = utc) =
        ZonedDateTime.of(2026, 11, day, h, m, 0, 0, zone)
    private fun ms(z: ZonedDateTime) = z.toInstant().toEpochMilli()

    // --- nextBatchAt ---

    @Test fun picksNextTimeLaterToday() {
        assertEquals(at(12, 30), BatchSchedulePolicy.nextBatchAt(listOf(t(9), t(12, 30), t(18)), at(10)))
    }

    @Test fun exactlyAtBatchTimeRollsToTheFollowingOne() {
        assertEquals(at(18), BatchSchedulePolicy.nextBatchAt(listOf(t(9), t(12, 30), t(18)), at(12, 30)))
    }

    @Test fun rollsToTomorrowAfterLastTime() {
        assertEquals(at(9, day = 6), BatchSchedulePolicy.nextBatchAt(listOf(t(9), t(12, 30), t(18)), at(18, 1)))
    }

    @Test fun rollsAcrossMonthEnd() {
        val now = ZonedDateTime.of(2026, 11, 30, 23, 0, 0, 0, utc)
        assertEquals(ZonedDateTime.of(2026, 12, 1, 9, 0, 0, 0, utc), BatchSchedulePolicy.nextBatchAt(emptyList(), now))
    }

    @Test fun emptyTimesUseDefaults() {
        assertEquals(BatchSchedulePolicy.DEFAULT_BATCH_TIMES, BatchSchedulePolicy.effectiveTimes(emptyList()))
        assertEquals(at(9), BatchSchedulePolicy.nextBatchAt(emptyList(), at(7)))
        assertEquals(at(12, 30), BatchSchedulePolicy.nextBatchAt(emptyList(), at(9)))
        assertEquals(at(18), BatchSchedulePolicy.nextBatchAt(emptyList(), at(13)))
    }

    @Test fun unsortedAndDuplicateTimesAreNormalised() {
        assertEquals(listOf(t(8), t(20)), BatchSchedulePolicy.effectiveTimes(listOf(t(20), t(8), t(20))))
        assertEquals(at(20), BatchSchedulePolicy.nextBatchAt(listOf(t(20), t(8)), at(9)))
    }

    @Test fun singleTimeRollsDaily() {
        assertEquals(at(12, day = 6), BatchSchedulePolicy.nextBatchAt(listOf(t(12)), at(12)))
    }

    @Test fun dstSpringForwardKeepsWallClockAndShiftsGapTimes() {
        // 2026-03-08 02:00 EST -> 03:00 EDT in New York.
        val saturdayEvening = ZonedDateTime.of(2026, 3, 7, 18, 30, 0, 0, ny)
        val next = BatchSchedulePolicy.nextBatchAt(listOf(t(12, 30)), saturdayEvening)
        assertEquals(ZonedDateTime.of(2026, 3, 8, 12, 30, 0, 0, ny), next)
        assertEquals(t(12, 30), next.toLocalTime())
        assertEquals(Duration.ofHours(17), Duration.between(saturdayEvening, next)) // 18h of wall clock, 17h elapsed

        // 02:30 does not exist that night: resolves to 03:30 EDT.
        val gap = BatchSchedulePolicy.nextBatchAt(listOf(t(2, 30)), ZonedDateTime.of(2026, 3, 8, 1, 0, 0, 0, ny))
        assertEquals(t(3, 30), gap.toLocalTime())
        assertEquals(8, gap.dayOfMonth)
    }

    @Test fun dstFallBackUsesEarlierOffsetAndNeverRepeatsABatch() {
        // 2026-11-01 02:00 EDT -> 01:00 EST in New York; 01:30 occurs twice.
        val firstPass = ZonedDateTime.of(2026, 11, 1, 1, 15, 0, 0, ny).withEarlierOffsetAtOverlap()
        val batch = BatchSchedulePolicy.nextBatchAt(listOf(t(1, 30)), firstPass)
        assertEquals(t(1, 30), batch.toLocalTime())
        assertEquals(1, batch.dayOfMonth)
        assertEquals(batch.withEarlierOffsetAtOverlap(), batch)

        // During the repeated hour (EST), today's 01:30 (EDT) is already past -> tomorrow.
        val repeated = ZonedDateTime.of(2026, 11, 1, 1, 45, 0, 0, ny).withLaterOffsetAtOverlap()
        val next = BatchSchedulePolicy.nextBatchAt(listOf(t(1, 30)), repeated)
        assertEquals(2, next.dayOfMonth)
        assertEquals(t(1, 30), next.toLocalTime())

        // A batch 12:30 Sat -> 12:30 Sun spans 25 elapsed hours.
        val sat = ZonedDateTime.of(2026, 10, 31, 12, 30, 0, 0, ny)
        assertEquals(Duration.ofHours(25), Duration.between(sat, BatchSchedulePolicy.nextBatchAt(listOf(t(12, 30)), sat)))
    }

    @Test fun nextBatchAtMillisMatchesZonedVersion() {
        assertEquals(ms(at(12, 30)), BatchSchedulePolicy.nextBatchAtMillis(emptyList(), ms(at(10)), utc))
    }

    // --- shouldHold ---

    private fun hold(
        lane: com.usagecontrol.core.model.Lane = batched,
        title: String? = "Shop",
        text: String? = "Sale today",
        personKey: String? = "Shop",
        lastDelivered: Long? = null,
        now: Long = ms(at(10)),
        cooldown: Int = 15,
    ) = BatchSchedulePolicy.shouldHold(lane, title, text, personKey, lastDelivered, now, cooldown)

    @Test fun batchedLaneHoldsByDefault() {
        assertEquals(HoldDecision.Hold("batched"), hold())
    }

    @Test fun nonBatchedLanesNeverHold() {
        LanePolicy.entries.filter { it != LanePolicy.Batched }.forEach { p ->
            assertEquals(HoldDecision.Deliver("not-batched"), hold(lane = batched.copy(policy = p)))
        }
    }

    @Test fun breakthroughBypassesHolding() {
        val withBreakthroughs = batched.copy(breakthroughsJson = """[{"person":"Mum"},"urgent"]""")
        assertEquals(HoldDecision.Deliver("breakthrough"), hold(lane = withBreakthroughs, title = "Mum", personKey = "mum-id"))
        assertEquals(HoldDecision.Deliver("breakthrough"), hold(lane = withBreakthroughs, text = "URGENT: call"))
        assertEquals(HoldDecision.Hold("batched"), hold(lane = withBreakthroughs))
        // Malformed breakthroughs never bypass.
        assertEquals(HoldDecision.Hold("batched"), hold(lane = batched.copy(breakthroughsJson = "[{oops")))
    }

    @Test fun senderCooldownBypassesHoldingOnlyWithinWindow() {
        val now = ms(at(10))
        assertEquals(HoldDecision.Deliver("sender-cooldown"), hold(lastDelivered = now - 14 * 60_000L, now = now))
        assertEquals(HoldDecision.Hold("batched"), hold(lastDelivered = now - 15 * 60_000L, now = now))
        assertEquals(HoldDecision.Hold("batched"), hold(lastDelivered = null, now = now))
    }

    @Test fun cooldownDisabledOrClockSkewNeverBypasses() {
        val now = ms(at(10))
        assertEquals(HoldDecision.Hold("batched"), hold(lastDelivered = now - 60_000L, now = now, cooldown = 0))
        assertEquals(HoldDecision.Hold("batched"), hold(lastDelivered = now - 60_000L, now = now, cooldown = -5))
        // A last-delivered timestamp in the future (clock change) is ignored.
        assertFalse(BatchSchedulePolicy.withinCooldown(now + 60_000L, now, 15))
    }

    // --- deliverEarly ---

    private val times = listOf(t(12, 30))
    private fun early(event: BreakpointEvent, now: ZonedDateTime, maxDelay: Int = 30) =
        BatchSchedulePolicy.deliverEarly(event, ms(at(10)), ms(now), times, utc, maxDelay)

    @Test fun breakpointsNeverDeliverBeforeTheBatchWindow() {
        BreakpointEvent.entries.forEach { e ->
            assertEquals(BreakpointDecision(false, "before-batch"), early(e, at(12, 29)))
        }
    }

    @Test fun breakpointsDeliverOnceBatchWindowHasPassed() {
        assertEquals(BreakpointDecision(true, "breakpoint-screen-off"), early(BreakpointEvent.ScreenOff, at(12, 35)))
        assertEquals(BreakpointDecision(true, "breakpoint-app-switch"), early(BreakpointEvent.AppSwitch, at(12, 31)))
    }

    @Test fun tickDefersUntilMaxDelayThenForcesDelivery() {
        assertEquals(BreakpointDecision(false, "deferred-awaiting-breakpoint"), early(BreakpointEvent.Tick, at(12, 30)))
        assertEquals(BreakpointDecision(false, "deferred-awaiting-breakpoint"), early(BreakpointEvent.Tick, at(12, 59)))
        assertEquals(BreakpointDecision(true, "max-delay"), early(BreakpointEvent.Tick, at(13, 0)))
        assertEquals(BreakpointDecision(true, "max-delay"), early(BreakpointEvent.Tick, at(17, 0)))
        assertEquals(ms(at(13, 0)), BatchSchedulePolicy.deferralDeadline(ms(at(12, 30)), 30))
    }

    @Test fun zeroMaxDelayDeliversAtBatchTime() {
        assertEquals(BreakpointDecision(true, "batch-due"), early(BreakpointEvent.Tick, at(12, 30), maxDelay = 0))
        assertEquals(ms(at(12, 30)), BatchSchedulePolicy.deferralDeadline(ms(at(12, 30)), -10))
    }

    @Test fun heldAfterLastBatchWaitsForTomorrow() {
        val heldEvening = ms(at(19))
        val d = BatchSchedulePolicy.deliverEarly(BreakpointEvent.ScreenOff, heldEvening, ms(at(23)), times, utc)
        assertFalse(d.deliver)
        assertTrue(
            BatchSchedulePolicy.deliverEarly(BreakpointEvent.ScreenOff, heldEvening, ms(at(12, 31, day = 6)), times, utc).deliver,
        )
    }

    // --- batchTimesJson ---

    @Test fun parsesAndSerialisesBatchTimes() {
        val parsed = BatchSchedulePolicy.parseBatchTimes("""["18:00", "09:00","12:30","9:00"]""")
        assertEquals(listOf(t(9), t(12, 30), t(18)), parsed)
        assertEquals("""["09:00","12:30","18:00"]""", BatchSchedulePolicy.toJson(parsed))
        assertEquals("[]", BatchSchedulePolicy.toJson(emptyList()))
        assertEquals(parsed, BatchSchedulePolicy.parseBatchTimes(BatchSchedulePolicy.toJson(parsed)))
    }

    @Test fun malformedBatchTimesAreSkippedOrEmpty() {
        assertEquals(emptyList<LocalTime>(), BatchSchedulePolicy.parseBatchTimes(null))
        assertEquals(emptyList<LocalTime>(), BatchSchedulePolicy.parseBatchTimes(""))
        assertEquals(emptyList<LocalTime>(), BatchSchedulePolicy.parseBatchTimes("[]"))
        assertEquals(emptyList<LocalTime>(), BatchSchedulePolicy.parseBatchTimes("09:00"))
        assertEquals(listOf(t(7)), BatchSchedulePolicy.parseBatchTimes("""["25:00","07:00","noon",12,"12:60"]"""))
    }

    @Test
    fun deliverEarlyAt_usesGivenDueTimeNotHeldSince() {
        val dueAt = 10_000_000L
        val m = 60_000L
        assertFalse(BatchSchedulePolicy.deliverEarlyAt(BreakpointEvent.ScreenOff, dueAt, dueAt - 1).deliver)
        assertTrue(BatchSchedulePolicy.deliverEarlyAt(BreakpointEvent.ScreenOff, dueAt, dueAt).deliver)
        assertFalse(BatchSchedulePolicy.deliverEarlyAt(BreakpointEvent.Tick, dueAt, dueAt + 29 * m, 30).deliver)
        assertEquals("max-delay", BatchSchedulePolicy.deliverEarlyAt(BreakpointEvent.Tick, dueAt, dueAt + 30 * m, 30).reason)
    }
}
