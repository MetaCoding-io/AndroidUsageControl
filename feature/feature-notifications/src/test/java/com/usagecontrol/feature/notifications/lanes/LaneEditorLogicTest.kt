package com.usagecontrol.feature.notifications.lanes

import com.usagecontrol.core.model.DefaultLanes
import com.usagecontrol.core.model.LanePolicy
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LaneEditorLogicTest {

    private val lanes = DefaultLanes.all
    private fun draft(name: String, id: Long = 0, decay: Int = 60) =
        LaneDraft(id = id, name = name, colorArgb = 0, decayMinutes = decay)

    @Test
    fun `valid new lane passes`() {
        assertNull(LaneEditorLogic.validate(draft("Shopping"), lanes))
    }

    @Test
    fun `blank, too long and duplicate names are rejected`() {
        assertEquals("Name is required", LaneEditorLogic.validate(draft("   "), lanes))
        assertTrue(LaneEditorLogic.validate(draft("x".repeat(25)), lanes)!!.contains("at most"))
        assertTrue(LaneEditorLogic.validate(draft(" quiet "), lanes)!!.contains("already exists"))
    }

    @Test
    fun `renaming a lane to its own name is not a duplicate`() {
        assertNull(LaneEditorLogic.validate(draft("Quiet", id = DefaultLanes.QUIET_ID), lanes))
    }

    @Test
    fun `decay out of range is rejected, boundaries accepted`() {
        assertTrue(LaneEditorLogic.validate(draft("A", decay = -1), lanes)!!.contains("Decay"))
        assertTrue(LaneEditorLogic.validate(draft("A", decay = LaneEditorLogic.MAX_DECAY_MINUTES + 1), lanes)!!.contains("Decay"))
        assertNull(LaneEditorLogic.validate(draft("A", decay = 0), lanes))
        assertNull(LaneEditorLogic.validate(draft("A", decay = LaneEditorLogic.MAX_DECAY_MINUTES), lanes))
    }

    @Test
    fun `breakthroughs round-trip through JSON including quotes and unicode`() {
        val items = listOf("Mum", "say \"hi\"", "back\\slash", "naïve ✓", "tab\there")
        val json = LaneEditorLogic.encodeBreakthroughs(items)
        assertEquals(items, LaneEditorLogic.decodeBreakthroughs(json))
        assertEquals("[]", LaneEditorLogic.encodeBreakthroughs(emptyList()))
        assertEquals(listOf("A"), LaneEditorLogic.decodeBreakthroughs("[\"\\u0041\"]"))
    }

    @Test
    fun `malformed breakthroughs JSON degrades to what parsed`() {
        assertTrue(LaneEditorLogic.decodeBreakthroughs(null).isEmpty())
        assertTrue(LaneEditorLogic.decodeBreakthroughs("").isEmpty())
        assertTrue(LaneEditorLogic.decodeBreakthroughs("{\"a\":1}").isEmpty())
        assertEquals(listOf("ok"), LaneEditorLogic.decodeBreakthroughs("[\"ok\", 42]"))
        assertEquals(listOf("ok"), LaneEditorLogic.decodeBreakthroughs("[\"ok\", \"unterminated]"))
        assertEquals(emptyList<String>(), LaneEditorLogic.decodeBreakthroughs("[\"\\u00G1\"]"))
    }

    @Test
    fun `parse breakthroughs trims, splits and de-duplicates case-insensitively`() {
        assertEquals(listOf("Mum", "boss", "urgent"), LaneEditorLogic.parseBreakthroughs(" Mum, boss,,\nurgent, mum "))
        assertTrue(LaneEditorLogic.parseBreakthroughs("  , ").isEmpty())
    }

    @Test
    fun `lane to draft and back preserves fields and blank sound becomes null`() {
        val quiet = lanes.first { it.id == DefaultLanes.QUIET_ID }
        val back = LaneEditorLogic.toLane(LaneEditorLogic.fromLane(quiet))
        assertEquals(quiet, back)
        val withSound = LaneEditorLogic.toLane(LaneDraft(name = " X ", colorArgb = 1, policy = LanePolicy.Digest, sound = "  "))
        assertNull(withSound.sound)
        assertEquals("X", withSound.name)
    }

    @Test
    fun `next sort order and decay formatting`() {
        assertEquals(6, LaneEditorLogic.nextSortOrder(lanes))
        assertEquals(0, LaneEditorLogic.nextSortOrder(emptyList()))
        assertEquals("Never", LaneEditorLogic.formatDecay(0))
        assertEquals("3 h", LaneEditorLogic.formatDecay(180))
        assertEquals("1 d", LaneEditorLogic.formatDecay(1440))
        assertEquals("45 min", LaneEditorLogic.formatDecay(45))
    }

    // -- batch times --

    private fun t(h: Int, m: Int) = LocalTime.of(h, m)

    private fun added(times: List<LocalTime>, text: String): List<LocalTime> =
        (LaneEditorLogic.addBatchTime(times, text) as LaneEditorLogic.BatchTimeEdit.Added).times

    private fun rejected(times: List<LocalTime>, text: String): String =
        (LaneEditorLogic.addBatchTime(times, text) as LaneEditorLogic.BatchTimeEdit.Rejected).error

    @Test
    fun `batch times round-trip through the lane and keep the seeded default`() {
        val lane = DefaultLanes.all.first { it.id == DefaultLanes.BATCHED_ID }
        val draft = LaneEditorLogic.fromLane(lane)
        assertEquals(listOf(t(9, 0), t(12, 30), t(18, 0)), draft.batchTimes)
        // Saving an unrelated edit must not wipe the lane's batch times.
        assertEquals(DefaultLanes.BATCHED_TIMES_JSON, LaneEditorLogic.toLane(draft.copy(name = "Later")).batchTimesJson)
    }

    @Test
    fun `adding batch times sorts and accepts colon-less digits`() {
        assertEquals(listOf(t(9, 30), t(12, 30)), added(listOf(t(12, 30)), "9:30"))
        assertEquals(listOf(t(9, 30)), added(emptyList(), "930"))
        assertEquals(listOf(t(12, 30)), added(emptyList(), " 1230 "))
        assertEquals(listOf(t(0, 0)), added(emptyList(), "00:00"))
    }

    @Test
    fun `invalid, duplicate and excess batch times are rejected`() {
        assertTrue(rejected(emptyList(), "").contains("HH:mm"))
        assertTrue(rejected(emptyList(), "25:00").contains("HH:mm"))
        assertTrue(rejected(emptyList(), "12:60").contains("HH:mm"))
        assertTrue(rejected(emptyList(), "noon").contains("HH:mm"))
        assertTrue(rejected(emptyList(), "12").contains("HH:mm"))
        assertTrue(rejected(listOf(t(12, 30)), "1230").contains("already"))
        val full = (0 until LaneEditorLogic.MAX_BATCH_TIMES).map { t(it, 0) }
        assertTrue(rejected(full, "23:00").contains("At most"))
    }

    @Test
    fun `removing a batch time and an empty list saving as defaults`() {
        assertEquals(listOf(t(9, 0)), LaneEditorLogic.removeBatchTime(listOf(t(9, 0), t(18, 0)), t(18, 0)))
        assertEquals(listOf(t(9, 0)), LaneEditorLogic.removeBatchTime(listOf(t(9, 0)), t(7, 0)))
        val draft = LaneDraft(name = "B", colorArgb = 0, batchTimes = emptyList())
        assertEquals("[]", LaneEditorLogic.toLane(draft).batchTimesJson)
        assertTrue(LaneEditorLogic.defaultBatchTimesLabel().contains("12:30"))
    }

    @Test
    fun `schedule change detects policy and time edits only`() {
        val lane = DefaultLanes.all.first { it.id == DefaultLanes.BATCHED_ID }
        val draft = LaneEditorLogic.fromLane(lane)
        assertFalse(LaneEditorLogic.scheduleChanged(lane, draft.copy(name = "Renamed", decayMinutes = 60)))
        assertTrue(LaneEditorLogic.scheduleChanged(lane, draft.copy(batchTimes = listOf(t(10, 0)))))
        assertTrue(LaneEditorLogic.scheduleChanged(lane, draft.copy(policy = LanePolicy.Quiet)))
        // A new lane has nothing held yet.
        assertFalse(LaneEditorLogic.scheduleChanged(null, draft))
    }
}
