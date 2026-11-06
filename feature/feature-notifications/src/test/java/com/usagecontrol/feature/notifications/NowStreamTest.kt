package com.usagecontrol.feature.notifications

import com.usagecontrol.core.database.dao.LaneHeldCountRow
import com.usagecontrol.core.model.DefaultLanes
import com.usagecontrol.core.model.LanePolicy
import com.usagecontrol.core.model.NotificationRecord
import com.usagecontrol.core.model.ProvisionalLane
import com.usagecontrol.core.ui.theme.Lane
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class NowStreamTest {

    private val zone = ZoneId.of("America/New_York")
    private val now = at(2026, 11, 4, 15, 0)

    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int): Long =
        LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    private fun row(
        id: Long,
        timestamp: Long = now,
        pkg: String = "com.example.chat",
        appName: String = "Chat",
        title: String? = "Alice",
        text: String? = "hello",
        groupKey: String? = null,
        lane: String? = ProvisionalLane.PEOPLE.name,
    ) = NotificationRecord(
        id = id,
        packageName = pkg,
        appName = appName,
        title = title,
        text = text,
        subText = null,
        category = null,
        priority = 0,
        timestamp = timestamp,
        groupKey = groupKey,
        isOngoing = false,
        provisionalLane = lane,
    )

    // -- toLane --

    @Test
    fun toLane_mapsEveryProvisionalLane() {
        assertEquals(Lane.Live, toLane(ProvisionalLane.PRIORITY))
        assertEquals(Lane.People, toLane(ProvisionalLane.PEOPLE))
        assertEquals(Lane.Work, toLane(ProvisionalLane.UPDATES))
        assertEquals(Lane.Noise, toLane(ProvisionalLane.QUIET))
    }

    @Test
    fun lane_nullOrUnknownName_fallsBackToUpdatesLane() {
        assertEquals(Lane.Work, toLane(null))
        assertEquals(Lane.Work, row(1, lane = null).lane)
        assertEquals(Lane.Work, row(1, lane = "BOGUS").lane)
        assertEquals(Lane.Noise, row(1, lane = "QUIET").lane)
    }

    // -- sectionize --

    @Test
    fun sectionize_splitsNowEarlierTodayAndOlder() {
        val justNow = row(1, timestamp = now - 5 * 60_000L)
        val edgeOfHour = row(2, timestamp = now - 60 * 60_000L) // exactly 1h ago: not "Now"
        val morning = row(3, timestamp = at(2026, 11, 4, 0, 0)) // start of day boundary
        val lateYesterday = row(4, timestamp = at(2026, 11, 3, 23, 59))
        val lastWeek = row(5, timestamp = at(2026, 10, 28, 9, 0))

        val sections = sectionize(listOf(justNow, edgeOfHour, morning, lateYesterday, lastWeek), now, zone)

        assertEquals(
            listOf(
                NowSection.NOW to listOf(justNow),
                NowSection.EARLIER_TODAY to listOf(edgeOfHour, morning),
                NowSection.OLDER to listOf(lateYesterday, lastWeek),
            ),
            sections,
        )
    }

    @Test
    fun sectionize_emptyInput_returnsNoSections() {
        assertTrue(sectionize(emptyList(), now, zone).isEmpty())
    }

    @Test
    fun sectionize_omitsEmptySections_andTreatsFutureRowsAsNow() {
        val future = row(1, timestamp = now + 10 * 60_000L)
        val old = row(2, timestamp = at(2026, 1, 1, 12, 0))

        val sections = sectionize(listOf(future, old), now, zone)

        assertEquals(listOf(NowSection.NOW, NowSection.OLDER), sections.map { it.first })
    }

    @Test
    fun sectionize_withinFirstHourOfDay_yesterdayRowIsNowNotEarlierToday() {
        val shortlyAfterMidnight = at(2026, 11, 4, 0, 20)
        val tenMinutesBeforeMidnight = row(1, timestamp = at(2026, 11, 3, 23, 50))

        val sections = sectionize(listOf(tenMinutesBeforeMidnight), shortlyAfterMidnight, zone)

        assertEquals(NowSection.NOW, sections.single().first)
    }

    @Test
    fun sectionize_usesGivenZoneForDayBoundary() {
        // 03:00 UTC on Nov 4 is still Nov 3 in New York.
        val utcNow = at(2026, 11, 4, 15, 0)
        val r = row(1, timestamp = java.time.Instant.parse("2026-11-04T03:00:00Z").toEpochMilli())

        assertEquals(NowSection.OLDER, sectionize(listOf(r), utcNow, zone).single().first)
        assertEquals(NowSection.EARLIER_TODAY, sectionize(listOf(r), utcNow, ZoneId.of("UTC")).single().first)
    }

    // -- bundle --

    @Test
    fun bundle_sameGroupKeyWithTwoRows_becomesBundle() {
        val a = row(1, timestamp = now, groupKey = "thread-1")
        val other = row(2, timestamp = now - 1, pkg = "com.example.mail", appName = "Mail")
        val b = row(3, timestamp = now - 2, groupKey = "thread-1")

        val items = bundle(listOf(a, other, b))

        assertEquals(2, items.size)
        val bundleItem = items[0] as BundleItem
        assertEquals(listOf(a, b), bundleItem.rows)
        assertEquals("thread-1", bundleItem.groupKey)
        assertEquals(2, bundleItem.count)
        assertEquals(now, bundleItem.timestamp)
        assertEquals(Lane.People, bundleItem.lane)
        assertSame(other, (items[1] as SingleItem).record)
    }

    @Test
    fun bundle_singleRowGroup_staysSingle() {
        val a = row(1, groupKey = "thread-1")
        val b = row(2, groupKey = "thread-2")

        val items = bundle(listOf(a, b))

        assertEquals(listOf(SingleItem(a), SingleItem(b)), items)
    }

    @Test
    fun bundle_sameGroupKeyDifferentPackages_doNotMerge() {
        val a = row(1, pkg = "com.a", groupKey = "g")
        val b = row(2, pkg = "com.b", groupKey = "g")

        assertTrue(bundle(listOf(a, b)).all { it is SingleItem })
    }

    @Test
    fun bundle_updatesAndQuietLanesBundlePerApp_evenWithoutGroupKey() {
        val u1 = row(1, pkg = "com.shop", appName = "Shop", lane = "UPDATES")
        val q1 = row(2, pkg = "com.shop", appName = "Shop", lane = "QUIET", groupKey = "promo")
        val u2 = row(3, pkg = "com.shop", appName = "Shop", lane = "UPDATES", groupKey = "orders")
        val q2 = row(4, pkg = "com.shop", appName = "Shop", lane = "QUIET")
        val otherApp = row(5, pkg = "com.news", appName = "News", lane = "UPDATES")

        val items = bundle(listOf(u1, q1, u2, q2, otherApp))

        assertEquals(3, items.size)
        val updates = items[0] as BundleItem
        assertEquals(listOf(u1, u2), updates.rows)
        assertEquals(Lane.Work, updates.lane)
        val quiet = items[1] as BundleItem
        assertEquals(listOf(q1, q2), quiet.rows)
        assertEquals(Lane.Noise, quiet.lane)
        assertEquals(SingleItem(otherApp), items[2])
        assertTrue(updates.id != quiet.id)
    }

    @Test
    fun bundle_peopleAndPriorityWithoutGroupKey_neverBundle() {
        val rows = listOf(row(1), row(2), row(3, lane = "PRIORITY"), row(4, lane = "PRIORITY"))

        assertEquals(rows.map { SingleItem(it) }, bundle(rows))
    }

    @Test
    fun bundle_emptyAndBlankGroupKey() {
        assertTrue(bundle(emptyList()).isEmpty())
        val rows = listOf(row(1, groupKey = ""), row(2, groupKey = ""))
        assertTrue(bundle(rows).all { it is SingleItem })
    }

    @Test
    fun streamItemIds_areUniquePerItem() {
        val items = bundle(listOf(row(1), row(2), row(3, groupKey = "g"), row(4, groupKey = "g")))

        assertEquals(items.size, items.map { it.id }.toSet().size)
    }

    // -- filter --

    @Test
    fun filter_matchesTitleTextAndAppNameCaseInsensitively() {
        val byTitle = row(1, title = "Dinner plans", text = "x", appName = "Chat")
        val byText = row(2, title = "x", text = "Your PARCEL shipped", appName = "Mail")
        val byApp = row(3, title = "x", text = "y", appName = "Bank of Things")
        val none = row(4, title = "x", text = "y", appName = "Chat")

        val all = listOf(byTitle, byText, byApp, none)

        assertEquals(listOf(byTitle), filter(all, "dinner"))
        assertEquals(listOf(byText), filter(all, "parcel"))
        assertEquals(listOf(byApp), filter(all, "  BANK "))
    }

    @Test
    fun filter_blankQueryReturnsAll_andNullFieldsDoNotMatchOrCrash() {
        val nulls = row(1, title = null, text = null, appName = "App")
        val rows = listOf(nulls, row(2))

        assertSame(rows, filter(rows, ""))
        assertSame(rows, filter(rows, "   "))
        assertTrue(filter(rows, "zzz").isEmpty())
        assertEquals(listOf(nulls), filter(rows, "app"))
    }

    @Test
    fun filter_treatsRegexAndLikeCharactersLiterally() {
        val pct = row(1, title = "50% off")
        val plain = row(2, title = "500 off")

        assertEquals(listOf(pct), filter(listOf(pct, plain), "%"))
        assertTrue(filter(listOf(plain), ".*").isEmpty())
    }

    // -- snoozeDurationUntil --

    private val minute = 60_000L
    private val hour = 60 * minute

    @Test
    fun snoozeDurationUntil_laterToday_isSameDay() {
        assertEquals(2 * hour + 30 * minute, snoozeDurationUntil(17, 30, now, zone))
    }

    @Test
    fun snoozeDurationUntil_earlierClockTime_rollsToTomorrow() {
        // 15:00 -> 09:00 next day
        assertEquals(18 * hour, snoozeDurationUntil(9, 0, now, zone))
    }

    @Test
    fun snoozeDurationUntil_exactlyNow_isTomorrowNotZero() {
        assertEquals(24 * hour, snoozeDurationUntil(15, 0, now, zone))
    }

    @Test
    fun snoozeDurationUntil_oneMinuteAhead_isOneMinute() {
        assertEquals(minute, snoozeDurationUntil(15, 1, now, zone))
    }

    @Test
    fun snoozeDurationUntil_ignoresSecondsInNow() {
        val withSeconds = now + 45_000L
        assertEquals(minute - 45_000L, snoozeDurationUntil(15, 1, withSeconds, zone))
    }

    @Test
    fun snoozeDurationUntil_acrossMidnight() {
        val lateNight = at(2026, 11, 4, 23, 50)
        assertEquals(20 * minute, snoozeDurationUntil(0, 10, lateNight, zone))
    }

    @Test
    fun snoozeDurationUntil_fallBackDay_countsTheExtraHour() {
        // DST ends 2026-11-01 02:00 in New York: 23:00 -> 08:00 spans 10 real hours.
        val before = at(2026, 10, 31, 23, 0)
        assertEquals(10 * hour, snoozeDurationUntil(8, 0, before, zone))
    }

    @Test
    fun snoozeDurationUntil_springForwardGap_shiftsForward() {
        // 02:30 does not exist on 2026-03-08; it resolves to 03:30 EDT, 1.5 h after 01:00 EST.
        val before = at(2026, 3, 8, 1, 0)
        assertEquals(hour + 30 * minute, snoozeDurationUntil(2, 30, before, zone))
    }

    @Test
    fun snoozeDurationUntil_alwaysPositiveAndAtMostOneDay() {
        for (h in 0..23) for (m in listOf(0, 59)) {
            val d = snoozeDurationUntil(h, m, now, zone)
            assertTrue("$h:$m -> $d", d in 1..24 * hour)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun snoozeDurationUntil_hourOutOfRange_throws() {
        snoozeDurationUntil(24, 0, now, zone)
    }

    @Test(expected = IllegalArgumentException::class)
    fun snoozeDurationUntil_negativeMinute_throws() {
        snoozeDurationUntil(9, -1, now, zone)
    }

    // -- nextBatch / formatBatchTime / heroLabel --

    private val batched = DefaultLanes.all.first { it.id == DefaultLanes.BATCHED_ID }
    private val evening = batched.copy(id = 10, name = "Evening", batchTimesJson = "[\"21:00\"]", sortOrder = 7)

    @Test
    fun nextBatch_nothingHeld_showsDefaultBatchedLaneNextTime() {
        val ui = nextBatch(emptyList(), DefaultLanes.all, now, zone)!!
        assertEquals(DefaultLanes.BATCHED_ID, ui.laneId)
        assertEquals(at(2026, 11, 4, 18, 0), ui.atMillis)
        assertEquals(0, ui.heldCount)
        assertFalse(ui.due)
        assertEquals(batched.colorArgb, ui.colorArgb)
    }

    @Test
    fun nextBatch_noBatchedLaneAndNothingHeld_isNull() {
        val lanes = DefaultLanes.all.filter { it.policy != LanePolicy.Batched }
        assertNull(nextBatch(emptyList(), lanes, now, zone))
    }

    @Test
    fun nextBatch_heldLaneBeatsEarlierEmptyLane_andUsesHeldUntil() {
        val heldUntil = at(2026, 11, 4, 21, 0)
        val ui = nextBatch(listOf(LaneHeldCountRow(evening.id, 4, heldUntil)), DefaultLanes.all + evening, now, zone)!!
        assertEquals(evening.id, ui.laneId)
        assertEquals(heldUntil, ui.atMillis)
        assertEquals(4, ui.heldCount)
    }

    @Test
    fun nextBatch_twoHeldLanes_picksEarliest() {
        val held = listOf(
            LaneHeldCountRow(evening.id, 2, at(2026, 11, 4, 21, 0)),
            LaneHeldCountRow(batched.id, 5, at(2026, 11, 4, 18, 0)),
        )
        assertEquals(batched.id, nextBatch(held, DefaultLanes.all + evening, now, zone)!!.laneId)
    }

    @Test
    fun nextBatch_passedHeldUntil_isDue() {
        val ui = nextBatch(listOf(LaneHeldCountRow(batched.id, 1, now - 60_000)), DefaultLanes.all, now, zone)!!
        assertTrue(ui.due)
    }

    @Test
    fun nextBatch_nullHeldUntil_fallsBackToLaneSchedule() {
        val ui = nextBatch(listOf(LaneHeldCountRow(evening.id, 1, null)), DefaultLanes.all + evening, now, zone)!!
        assertEquals(at(2026, 11, 4, 21, 0), ui.atMillis)
    }

    @Test
    fun nextBatch_heldRowsForDeletedLaneOrZeroCount_areSkipped() {
        val held = listOf(LaneHeldCountRow(99, 3, now + 1000), LaneHeldCountRow(evening.id, 0, now + 1000))
        val ui = nextBatch(held, DefaultLanes.all + evening, now, zone)!!
        // Falls back to the soonest empty Batched lane.
        assertEquals(batched.id, ui.laneId)
        assertEquals(0, ui.heldCount)
    }

    @Test
    fun formatBatchTime_todayTomorrowLaterAndDue() {
        assertEquals("18:00", formatBatchTime(at(2026, 11, 4, 18, 0), now, zone))
        assertEquals("Tomorrow 09:00", formatBatchTime(at(2026, 11, 5, 9, 0), now, zone))
        assertEquals("Fri 12:30", formatBatchTime(at(2026, 11, 6, 12, 30), now, zone))
        assertEquals("Due now", formatBatchTime(now, now, zone))
        assertEquals("Due now", formatBatchTime(now - 1, now, zone))
    }

    @Test
    fun heroLabel_mentionsHeldOnlyWhenPositive() {
        assertEquals("interruptions today", heroLabel(0))
        assertEquals("interruptions today · 3 held", heroLabel(3))
    }
}
