package com.usagecontrol.core.rules

import com.usagecontrol.core.model.DefaultLanes
import com.usagecontrol.core.model.Lane
import com.usagecontrol.core.model.LanePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.ZonedDateTime

class MirrorPolicyTest {

    private val now = 1_000_000L
    private fun lane(id: Long) = DefaultLanes.all.first { it.id == id }

    private fun decide(
        lane: Lane?,
        ongoing: Boolean = false,
        own: Boolean = false,
        breakthrough: Boolean = false,
    ) = MirrorPolicy.decide(lane, ongoing, own, breakthrough, now)

    @Test fun nullLanePasses() {
        assertEquals(MirrorDecision.Pass("no-lane"), decide(null))
    }

    @Test fun instantLanesPass() {
        assertTrue(decide(lane(DefaultLanes.INSTANT_ID)) is MirrorDecision.Pass)
        assertTrue(decide(lane(DefaultLanes.PEOPLE_ID)) is MirrorDecision.Pass)
    }

    @Test fun ongoingOrLivePassesEvenInBlockedLane() {
        assertEquals(MirrorDecision.Pass("ongoing-or-live"), decide(lane(DefaultLanes.BLOCKED_ID), ongoing = true))
        assertEquals(MirrorDecision.Pass("ongoing-or-live"), decide(lane(DefaultLanes.QUIET_ID), ongoing = true))
    }

    @Test fun ownPackageIsLoopGuarded() {
        assertEquals(MirrorDecision.Pass("own-package"), decide(lane(DefaultLanes.QUIET_ID), own = true))
        assertEquals(MirrorDecision.Pass("own-package"), decide(lane(DefaultLanes.BLOCKED_ID), own = true))
    }

    @Test fun blockedBlocks() {
        assertEquals(MirrorDecision.Block("blocked"), decide(lane(DefaultLanes.BLOCKED_ID)))
    }

    @Test fun quietMirrorsSilentlyWithChannelGroupAndDecay() {
        val d = decide(lane(DefaultLanes.QUIET_ID)) as MirrorDecision.Mirror
        assertEquals("doorman_lane_4", d.channelId)
        assertEquals("doorman_lane_4", d.groupKey)
        assertTrue(d.silent)
        assertEquals(now + 720 * 60_000L, d.decayAtMillis)
    }

    @Test fun digestMirrorsSilently() {
        val digest = decide(lane(DefaultLanes.DIGEST_ID)) as MirrorDecision.Mirror
        assertEquals("doorman_lane_5", digest.channelId)
        assertTrue(digest.silent)
    }

    @Test fun batchedHoldsUntilNextBatchTime() {
        val utc = ZoneOffset.UTC
        val at1000 = ZonedDateTime.of(2026, 11, 5, 10, 0, 0, 0, utc).toInstant().toEpochMilli()
        val d = MirrorPolicy.decide(lane(DefaultLanes.BATCHED_ID), false, false, false, at1000, zone = utc)
            as MirrorDecision.Hold
        assertEquals(DefaultLanes.BATCHED_ID, d.laneId)
        assertEquals(at1000 + 150 * 60_000L, d.deliverAtMillis) // default 12:30
        assertEquals("batched", d.reason)

        val custom = MirrorPolicy.decide(
            lane(DefaultLanes.BATCHED_ID), false, false, false, at1000,
            batchTimes = listOf(LocalTime.of(10, 15)), zone = utc,
        ) as MirrorDecision.Hold
        assertEquals(at1000 + 15 * 60_000L, custom.deliverAtMillis)
    }

    @Test fun batchedSenderWithinCooldownMirrorsSilently() {
        val d = MirrorPolicy.decide(
            lane(DefaultLanes.BATCHED_ID), false, false, false, now,
            lastDeliveredForSenderMillis = now - 5 * 60_000L, cooldownMinutes = 15,
        ) as MirrorDecision.Mirror
        assertEquals("doorman_lane_3", d.channelId)
        assertTrue(d.silent)
        assertEquals("batched-sender-cooldown", d.reason)
        // Cooldown elapsed -> held again.
        assertTrue(
            MirrorPolicy.decide(
                lane(DefaultLanes.BATCHED_ID), false, false, false, now,
                lastDeliveredForSenderMillis = now - 15 * 60_000L, cooldownMinutes = 15,
            ) is MirrorDecision.Hold,
        )
    }

    @Test fun batchedBreakthroughAndOngoingStillPass() {
        assertEquals(MirrorDecision.Pass("breakthrough"), decide(lane(DefaultLanes.BATCHED_ID), breakthrough = true))
        assertEquals(MirrorDecision.Pass("ongoing-or-live"), decide(lane(DefaultLanes.BATCHED_ID), ongoing = true))
    }

    @Test fun decayZeroMeansNever() {
        val quiet = lane(DefaultLanes.QUIET_ID).copy(decayMinutes = 0)
        assertNull((decide(quiet) as MirrorDecision.Mirror).decayAtMillis)
        assertNull(MirrorPolicy.decayAt(now, -5))
    }

    @Test fun breakthroughPassesQuietAndBlocked() {
        assertEquals(MirrorDecision.Pass("breakthrough"), decide(lane(DefaultLanes.QUIET_ID), breakthrough = true))
        assertEquals(MirrorDecision.Pass("breakthrough"), decide(lane(DefaultLanes.BLOCKED_ID), breakthrough = true))
    }

    @Test fun customLaneUsesItsId() {
        val custom = Lane(id = 42, name = "Work", colorArgb = 0, policy = LanePolicy.Quiet, decayMinutes = 1)
        val d = decide(custom) as MirrorDecision.Mirror
        assertEquals("doorman_lane_42", d.channelId)
        assertEquals(now + 60_000L, d.decayAtMillis)
    }

    // --- breakthroughs parsing / matching ---

    @Test fun parsesAllSupportedShapes() {
        val json = """[ "urgent", {"person":"Alice"}, {"keyword":"OTP"}, {"type":"person","value":"Bob","x":1} ]"""
        assertEquals(
            listOf(
                Breakthrough(Breakthrough.Kind.KEYWORD, "urgent"),
                Breakthrough(Breakthrough.Kind.PERSON, "Alice"),
                Breakthrough(Breakthrough.Kind.KEYWORD, "OTP"),
                Breakthrough(Breakthrough.Kind.PERSON, "Bob"),
            ),
            MirrorPolicy.parseBreakthroughs(json),
        )
    }

    @Test fun parsesEscapes() {
        assertEquals(
            listOf(Breakthrough(Breakthrough.Kind.KEYWORD, "a\"bé")),
            MirrorPolicy.parseBreakthroughs("""["a\"bé"]"""),
        )
    }

    @Test fun malformedOrEmptyJsonYieldsNoBreakthroughs() {
        listOf(null, "", "   ", "[]", "[", "{}", "not json", """["a",]""", """[{"person":}]""",
            """["unterminated]""", """[{"person":["x"]}]""", """["a"] trailing""", """[{"foo":"bar"}]""", """["  "]""")
            .forEach { assertEquals("input=$it", emptyList<Breakthrough>(), MirrorPolicy.parseBreakthroughs(it)) }
    }

    @Test fun personMatchesTitleOrPersonKeyExactly() {
        val json = """[{"person":"alice"}]"""
        assertTrue(MirrorPolicy.breakthroughHit(json, "Alice", "hi"))
        assertTrue(MirrorPolicy.breakthroughHit(json, "Group chat", "hi", personKey = "ALICE"))
        assertFalse(MirrorPolicy.breakthroughHit(json, "Alice Smith", "hi"))
        assertFalse(MirrorPolicy.breakthroughHit(json, null, "alice said hi"))
    }

    @Test fun keywordMatchesTitleOrTextSubstring() {
        val json = """["urgent"]"""
        assertTrue(MirrorPolicy.breakthroughHit(json, "URGENT: server down", null))
        assertTrue(MirrorPolicy.breakthroughHit(json, "Ops", "this is urgent"))
        assertFalse(MirrorPolicy.breakthroughHit(json, "Ops", "all fine"))
        assertFalse(MirrorPolicy.breakthroughHit(json, null, null))
    }

    @Test fun defaultLaneBreakthroughsNeverHit() {
        assertFalse(MirrorPolicy.breakthroughHit(lane(DefaultLanes.QUIET_ID).breakthroughsJson, "Anyone", "anything"))
        assertFalse(MirrorPolicy.breakthroughHit("garbage", "garbage", "garbage"))
    }
}
