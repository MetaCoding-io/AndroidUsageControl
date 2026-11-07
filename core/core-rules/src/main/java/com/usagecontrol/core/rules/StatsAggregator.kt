package com.usagecontrol.core.rules

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/** One captured notification as the Stats dashboard sees it (R007). */
data class StatsEvent(
    val timestamp: Long,
    val packageName: String,
    val appName: String,
    val laneId: Long?,
)

/** A day's total foreground time from usage_records (date is yyyy-MM-dd). */
data class UsageDay(val date: LocalDate, val totalMs: Long)

/** Count (or duration) of one key this period against the period before. */
data class TrendRow(
    val key: String,
    val label: String,
    val current: Long,
    val previous: Long,
) {
    val delta: Long get() = current - previous

    /** Whole-percent change vs [previous]; null when there was nothing before (new). */
    val percentChange: Int?
        get() = if (previous == 0L) null else ((current - previous) * 100.0 / previous).roundToInt()
}

/** The window the dashboard compares: [days] days ending today, against the [days] days before. */
data class StatsPeriod(val start: LocalDate, val days: Int) {
    val endExclusive: LocalDate get() = start.plusDays(days.toLong())
    val previous: StatsPeriod get() = StatsPeriod(start.minusDays(days.toLong()), days)

    fun startMillis(zone: ZoneId): Long = start.atStartOfDay(zone).toInstant().toEpochMilli()
    fun endMillis(zone: ZoneId): Long = endExclusive.atStartOfDay(zone).toInstant().toEpochMilli()

    fun contains(date: LocalDate): Boolean = !date.isBefore(start) && date.isBefore(endExclusive)

    companion object {
        /** The [days] days ending with (and including) [today]. */
        fun endingOn(today: LocalDate, days: Int): StatsPeriod = StatsPeriod(today.minusDays(days - 1L), days)
    }
}

/**
 * Pure aggregations for the Stats dashboard (R007): volume over time, the hour-of-day by
 * weekday heatmap and this-period vs previous-period trends. JVM-testable without a device.
 */
object StatsAggregator {

    /** Rows of the heatmap, Monday first (ISO order). */
    val WEEKDAYS: List<DayOfWeek> = DayOfWeek.entries

    fun localDate(timestamp: Long, zone: ZoneId): LocalDate =
        Instant.ofEpochMilli(timestamp).atZone(zone).toLocalDate()

    /** Notifications per day across [period], one entry per day (zeros included), oldest first. */
    fun dailyVolume(events: List<StatsEvent>, period: StatsPeriod, zone: ZoneId): List<Int> {
        val counts = IntArray(period.days)
        for (e in events) {
            val date = localDate(e.timestamp, zone)
            if (!period.contains(date)) continue
            counts[(date.toEpochDay() - period.start.toEpochDay()).toInt()]++
        }
        return counts.toList()
    }

    /**
     * Counts by weekday (row, Monday = 0) and hour of day (column, 0..23), in [zone]. Only
     * events inside [period] count when it is given.
     */
    fun heatmap(events: List<StatsEvent>, zone: ZoneId, period: StatsPeriod? = null): List<List<Int>> {
        val grid = Array(7) { IntArray(24) }
        for (e in events) {
            val at = Instant.ofEpochMilli(e.timestamp).atZone(zone)
            if (period != null && !period.contains(at.toLocalDate())) continue
            grid[at.dayOfWeek.value - 1][at.hour]++
        }
        return grid.map { it.toList() }
    }

    /** Largest cell, at least 1, for normalising heatmap intensity. */
    fun heatmapMax(grid: List<List<Int>>): Int = grid.maxOfOrNull { row -> row.maxOrNull() ?: 0 }?.coerceAtLeast(1) ?: 1

    /**
     * Per-lane counts in [period] vs its previous period, busiest now first. [laneNames]
     * labels lanes; unrouted events (null lane) are grouped as "Unrouted".
     */
    fun laneTrend(
        events: List<StatsEvent>,
        period: StatsPeriod,
        zone: ZoneId,
        laneNames: Map<Long, String>,
    ): List<TrendRow> = trend(events, period, zone, limit = Int.MAX_VALUE) { e ->
        val id = e.laneId
        if (id == null) UNROUTED_KEY to "Unrouted" else id.toString() to (laneNames[id] ?: "Lane $id")
    }

    /** The [limit] apps with the most notifications in either period, busiest now first. */
    fun topAppTrend(events: List<StatsEvent>, period: StatsPeriod, zone: ZoneId, limit: Int = 5): List<TrendRow> =
        trend(events, period, zone, limit) { e -> e.packageName to e.appName.ifBlank { e.packageName } }

    /** Total notifications in [period] vs its previous period. */
    fun totalTrend(events: List<StatsEvent>, period: StatsPeriod, zone: ZoneId): TrendRow {
        var cur = 0L
        var prev = 0L
        val before = period.previous
        for (e in events) {
            val d = localDate(e.timestamp, zone)
            if (period.contains(d)) cur++ else if (before.contains(d)) prev++
        }
        return TrendRow(TOTAL_KEY, "All notifications", cur, prev)
    }

    /** Screen time per day across [period] (zeros for missing days), oldest first. */
    fun dailyUsage(days: List<UsageDay>, period: StatsPeriod): List<Long> {
        val out = LongArray(period.days)
        for (d in days) {
            if (!period.contains(d.date)) continue
            out[(d.date.toEpochDay() - period.start.toEpochDay()).toInt()] += d.totalMs
        }
        return out.toList()
    }

    /** Total screen time in [period] vs its previous period. */
    fun usageTrend(days: List<UsageDay>, period: StatsPeriod): TrendRow {
        val before = period.previous
        val cur = days.filter { period.contains(it.date) }.sumOf { it.totalMs }
        val prev = days.filter { before.contains(it.date) }.sumOf { it.totalMs }
        return TrendRow(TOTAL_KEY, "Screen time", cur, prev)
    }

    /** "+12%", "−30%", "new", or "same" for a trend row. */
    fun changeLabel(row: TrendRow): String {
        if (row.current == row.previous) return "same"
        val pct = row.percentChange ?: return "new"
        return if (pct >= 0) "+$pct%" else "−${-pct}%"
    }

    private inline fun trend(
        events: List<StatsEvent>,
        period: StatsPeriod,
        zone: ZoneId,
        limit: Int,
        keyOf: (StatsEvent) -> Pair<String, String>,
    ): List<TrendRow> {
        val before = period.previous
        val cur = LinkedHashMap<String, Long>()
        val prev = LinkedHashMap<String, Long>()
        val labels = HashMap<String, String>()
        for (e in events) {
            val d = localDate(e.timestamp, zone)
            val target = when {
                period.contains(d) -> cur
                before.contains(d) -> prev
                else -> continue
            }
            val (key, label) = keyOf(e)
            labels.putIfAbsent(key, label)
            target[key] = (target[key] ?: 0L) + 1
        }
        return (cur.keys + prev.keys)
            .map { TrendRow(it, labels[it] ?: it, cur[it] ?: 0L, prev[it] ?: 0L) }
            .sortedWith(compareByDescending<TrendRow> { it.current }.thenByDescending { it.previous }.thenBy { it.label })
            .take(limit)
    }

    const val TOTAL_KEY = "total"
    const val UNROUTED_KEY = "unrouted"
}
