package com.usagecontrol.core.rules

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** Snooze presets offered on a Doorman mirror's Snooze picker (R015), in display order. */
enum class SnoozePreset(val label: String) {
    ONE_HOUR("1 hour"),
    THIS_EVENING("This evening"),
    TOMORROW_MORNING("Tomorrow morning"),
}

/**
 * Pure snooze-until-a-time decisions for Doorman mirrors (R015); JVM-testable without a
 * device. All times are epoch millis; wall-clock presets resolve in [ZoneId].
 */
object SnoozePolicy {

    /** "This evening" lands at 18:00 local. */
    val EVENING: LocalTime = LocalTime.of(18, 0)

    /** "Tomorrow morning" lands at 08:00 local. */
    val MORNING: LocalTime = LocalTime.of(8, 0)

    /** A snooze shorter than this is treated as "now" and rejected by [isValid]. */
    const val MIN_SNOOZE_MS = 30_000L

    /** Snoozes are capped at a week so a mistyped picker can't hide a row for good. */
    const val MAX_SNOOZE_MS = 7L * 24 * 60 * 60_000L

    /**
     * When [preset] snoozes until, from [nowMillis]. "This evening" after 18:00 rolls to
     * tomorrow evening (the label is then shown as "Tomorrow evening" by [presetLabel]).
     */
    fun presetAt(preset: SnoozePreset, nowMillis: Long, zone: ZoneId): Long {
        val now = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMillis), zone)
        return when (preset) {
            SnoozePreset.ONE_HOUR -> nowMillis + 60 * 60_000L
            SnoozePreset.THIS_EVENING -> nextAt(EVENING, now)
            SnoozePreset.TOMORROW_MORNING ->
                now.toLocalDate().plusDays(1).atTime(MORNING).atZone(zone).toInstant().toEpochMilli()
        }
    }

    /** Label for [preset] at [nowMillis]: "This evening" becomes "Tomorrow evening" once 18:00 has passed. */
    fun presetLabel(preset: SnoozePreset, nowMillis: Long, zone: ZoneId): String {
        if (preset != SnoozePreset.THIS_EVENING) return preset.label
        val now = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMillis), zone)
        return if (now.toLocalTime().isBefore(EVENING)) preset.label else "Tomorrow evening"
    }

    /** The next [hour]:[minute] local time strictly after [nowMillis] (today, else tomorrow). */
    fun customAt(hour: Int, minute: Int, nowMillis: Long, zone: ZoneId): Long {
        require(hour in 0..23 && minute in 0..59) { "bad time $hour:$minute" }
        val now = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMillis), zone)
        return nextAt(LocalTime.of(hour, minute), now)
    }

    /** True when [untilMillis] is a sensible snooze target from [nowMillis]. */
    fun isValid(untilMillis: Long, nowMillis: Long): Boolean {
        val delta = untilMillis - nowMillis
        return delta >= MIN_SNOOZE_MS && delta <= MAX_SNOOZE_MS
    }

    /**
     * When to arm the single snooze alarm for the earliest snoozed row [nextSnoozedUntil]:
     * that time, or now when it is already overdue (e.g. after reboot). Null when nothing is snoozed.
     */
    fun alarmAt(nextSnoozedUntil: Long?, nowMillis: Long): Long? =
        nextSnoozedUntil?.coerceAtLeast(nowMillis)

    /** Rows due to re-post at [nowMillis]: those whose snooze time has come. */
    fun <T> due(rows: List<T>, nowMillis: Long, until: (T) -> Long?): List<T> =
        rows.filter { (until(it) ?: Long.MAX_VALUE) <= nowMillis }

    private fun nextAt(time: LocalTime, now: ZonedDateTime): Long {
        var at = now.toLocalDate().atTime(time).atZone(now.zone)
        if (!at.isAfter(now)) at = at.plusDays(1)
        return at.toInstant().toEpochMilli()
    }
}
