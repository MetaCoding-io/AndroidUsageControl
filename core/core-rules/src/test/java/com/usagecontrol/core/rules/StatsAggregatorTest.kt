package com.usagecontrol.core.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class StatsAggregatorTest {

    private val zone = ZoneId.of("UTC")
    private val today = LocalDate.of(2026, 11, 6) // a Friday
    private val week = StatsPeriod.endingOn(today, 7)

    private fun ev(day: LocalDate, hour: Int, pkg: String = "com.chat", app: String = "Chat", lane: Long? = 1) =
        StatsEvent(LocalDateTime.of(day, java.time.LocalTime.of(hour, 0)).atZone(zone).toInstant().toEpochMilli(), pkg, app, lane)

    @Test fun periodBoundsAndPrevious() {
        assertEquals(LocalDate.of(2026, 10, 31), week.start)
        assertEquals(LocalDate.of(2026, 11, 7), week.endExclusive)
        assertEquals(LocalDate.of(2026, 10, 24), week.previous.start)
        assertEquals(7, week.previous.days)
    }

    @Test fun dailyVolumeHasOneSlotPerDayIncludingZeros() {
        val events = listOf(ev(today, 9), ev(today, 10), ev(today.minusDays(6), 1), ev(today.minusDays(7), 1))
        assertEquals(listOf(1, 0, 0, 0, 0, 0, 2), StatsAggregator.dailyVolume(events, week, zone))
    }

    @Test fun heatmapIsWeekdayByHourMondayFirst() {
        val monday = LocalDate.of(2026, 11, 2)
        val grid = StatsAggregator.heatmap(listOf(ev(monday, 8), ev(monday, 8), ev(today, 23)), zone)
        assertEquals(7, grid.size)
        assertEquals(24, grid[0].size)
        assertEquals(2, grid[0][8])
        assertEquals(1, grid[4][23]) // Friday
        assertEquals(2, StatsAggregator.heatmapMax(grid))
        assertEquals(1, StatsAggregator.heatmapMax(StatsAggregator.heatmap(emptyList(), zone)))
    }

    @Test fun heatmapRespectsPeriod() {
        val grid = StatsAggregator.heatmap(listOf(ev(today, 8), ev(today.minusDays(10), 8)), zone, week)
        assertEquals(1, grid.sumOf { it.sum() })
    }

    @Test fun laneTrendComparesWithPreviousWeek() {
        val events = listOf(
            ev(today, 9, lane = 1), ev(today, 9, lane = 1), ev(today, 9, lane = 2),
            ev(today.minusDays(8), 9, lane = 1), ev(today.minusDays(8), 9, lane = 3), ev(today, 9, lane = null),
        )
        val rows = StatsAggregator.laneTrend(events, week, zone, mapOf(1L to "Quiet", 2L to "Batched"))
        assertEquals(listOf("Quiet", "Batched", "Unrouted", "Lane 3"), rows.map { it.label })
        assertEquals(2L, rows[0].current)
        assertEquals(1L, rows[0].previous)
        assertEquals(100, rows[0].percentChange)
        assertNull(rows[1].percentChange)
        assertEquals(-100, rows[3].percentChange)
    }

    @Test fun topAppsAreLimitedAndLabelledByAppName() {
        val events = (1..6).flatMap { n -> List(n) { ev(today, 9, pkg = "p$n", app = if (n == 6) "" else "App$n") } }
        val rows = StatsAggregator.topAppTrend(events, week, zone, limit = 3)
        assertEquals(listOf("p6", "App5", "App4"), rows.map { it.label })
    }

    @Test fun totalTrendIgnoresOlderEvents() {
        val events = listOf(ev(today, 1), ev(today.minusDays(7), 1), ev(today.minusDays(13), 1), ev(today.minusDays(14), 1))
        val t = StatsAggregator.totalTrend(events, week, zone)
        assertEquals(1L, t.current)
        assertEquals(2L, t.previous)
        assertEquals(-50, t.percentChange)
        assertEquals("−50%", StatsAggregator.changeLabel(t))
    }

    @Test fun usageDailyAndTrend() {
        val days = listOf(UsageDay(today, 3_600_000), UsageDay(today.minusDays(1), 1_800_000), UsageDay(today.minusDays(8), 2_700_000))
        assertEquals(listOf(0L, 0L, 0L, 0L, 0L, 1_800_000L, 3_600_000L), StatsAggregator.dailyUsage(days, week))
        val t = StatsAggregator.usageTrend(days, week)
        assertEquals(5_400_000L, t.current)
        assertEquals(2_700_000L, t.previous)
        assertEquals("+100%", StatsAggregator.changeLabel(t))
    }

    @Test fun changeLabels() {
        assertEquals("same", StatsAggregator.changeLabel(TrendRow("k", "k", 0, 0)))
        assertEquals("new", StatsAggregator.changeLabel(TrendRow("k", "k", 3, 0)))
        assertEquals("+33%", StatsAggregator.changeLabel(TrendRow("k", "k", 4, 3)))
    }
}
