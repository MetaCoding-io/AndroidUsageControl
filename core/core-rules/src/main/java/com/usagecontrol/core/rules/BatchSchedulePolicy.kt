package com.usagecontrol.core.rules

import com.usagecontrol.core.model.Lane
import com.usagecontrol.core.model.LanePolicy
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/** Whether a Batched-lane notification should be held for the next batch or delivered now. */
sealed interface HoldDecision {
    /** A short machine-readable reason, logged under the "Batch" tag. */
    val reason: String

    data class Hold(override val reason: String) : HoldDecision

    data class Deliver(override val reason: String) : HoldDecision
}

/** Moments at which a due-but-deferred batch may be delivered. */
enum class BreakpointEvent {
    /** The screen turned off: the user just put the phone down. */
    ScreenOff,

    /** The foreground app changed: a natural pause between tasks. */
    AppSwitch,

    /** A scheduled check (the batch alarm itself); only the max-delay bound applies. */
    Tick,
}

/** Outcome of [BatchSchedulePolicy.deliverEarly]. */
data class BreakpointDecision(val deliver: Boolean, val reason: String)

/**
 * Pure batching schedule rules (S03). Times are wall-clock [LocalTime]s resolved in the
 * caller's zone so a 12:30 batch stays at 12:30 across DST transitions.
 */
object BatchSchedulePolicy {

    /** Batch times used when a lane has none configured. */
    val DEFAULT_BATCH_TIMES: List<LocalTime> =
        listOf(LocalTime.of(9, 0), LocalTime.of(12, 30), LocalTime.of(18, 0))

    /** A sender delivered within this many minutes keeps delivering (live conversation). */
    const val DEFAULT_COOLDOWN_MINUTES = 15

    /** A due batch is never deferred waiting for a breakpoint longer than this. */
    const val DEFAULT_MAX_DELAY_MINUTES = 30

    private val HH_MM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    /** Sorted, de-duplicated [batchTimes], or [DEFAULT_BATCH_TIMES] when empty. */
    fun effectiveTimes(batchTimes: List<LocalTime>): List<LocalTime> =
        batchTimes.map { it.withSecond(0).withNano(0) }.distinct().sorted().ifEmpty { DEFAULT_BATCH_TIMES }

    /**
     * The first batch strictly after [now], rolling to tomorrow after the last time of day.
     * A time inside a DST gap resolves to the shifted local time (e.g. 02:30 -> 03:30);
     * a time inside a DST overlap resolves to its earlier offset.
     */
    fun nextBatchAt(batchTimes: List<LocalTime>, now: ZonedDateTime): ZonedDateTime {
        val times = effectiveTimes(batchTimes)
        val today = now.toLocalDate()
        // Two days always suffice: tomorrow's first time is > 24h-ish away; 3 guards DST edge cases.
        for (dayOffset in 0L..2L) {
            val date = today.plusDays(dayOffset)
            for (t in times) {
                val candidate = ZonedDateTime.of(date, t, now.zone)
                if (candidate.isAfter(now)) return candidate
            }
        }
        error("no batch time found after $now") // unreachable: times is never empty
    }

    fun nextBatchAtMillis(batchTimes: List<LocalTime>, nowMillis: Long, zone: ZoneId): Long =
        nextBatchAt(batchTimes, Instant.ofEpochMilli(nowMillis).atZone(zone)).toInstant().toEpochMilli()

    /**
     * Decides whether a notification in [lane] is held. Only Batched lanes hold. A
     * breakthrough (parsed via [MirrorPolicy.breakthroughHit]) always delivers, as does a
     * sender delivered within [cooldownMinutes] (an ongoing conversation is not batched).
     * [cooldownMinutes] <= 0 disables the cooldown bypass.
     */
    fun shouldHold(
        lane: Lane,
        title: String?,
        text: String?,
        personKey: String?,
        lastDeliveredForSenderMillis: Long?,
        nowMillis: Long,
        cooldownMinutes: Int = DEFAULT_COOLDOWN_MINUTES,
    ): HoldDecision {
        if (lane.policy != LanePolicy.Batched) return HoldDecision.Deliver("not-batched")
        if (MirrorPolicy.breakthroughHit(lane.breakthroughsJson, title, text, personKey)) {
            return HoldDecision.Deliver("breakthrough")
        }
        if (withinCooldown(lastDeliveredForSenderMillis, nowMillis, cooldownMinutes)) {
            return HoldDecision.Deliver("sender-cooldown")
        }
        return HoldDecision.Hold("batched")
    }

    /** True when the sender was delivered less than [cooldownMinutes] before [nowMillis]. */
    fun withinCooldown(lastDeliveredMillis: Long?, nowMillis: Long, cooldownMinutes: Int): Boolean {
        if (lastDeliveredMillis == null || cooldownMinutes <= 0) return false
        val elapsed = nowMillis - lastDeliveredMillis
        return elapsed >= 0 && elapsed < cooldownMinutes * 60_000L
    }

    /**
     * Bounded breakpoint delivery for a batch held since [heldSinceMillis]. Nothing is
     * delivered before its batch time (the next batch after [heldSinceMillis]). Once due,
     * a [BreakpointEvent.ScreenOff]/[BreakpointEvent.AppSwitch] delivers immediately, while a
     * [BreakpointEvent.Tick] defers until [maxDelayMinutes] past the batch time, so a batch is
     * never deferred longer than that. [maxDelayMinutes] <= 0 means no deferral at all.
     */
    fun deliverEarly(
        event: BreakpointEvent,
        heldSinceMillis: Long,
        nowMillis: Long,
        batchTimes: List<LocalTime>,
        zone: ZoneId,
        maxDelayMinutes: Int = DEFAULT_MAX_DELAY_MINUTES,
    ): BreakpointDecision {
        val dueAt = nextBatchAtMillis(batchTimes, heldSinceMillis, zone)
        return deliverEarlyAt(event, dueAt, nowMillis, maxDelayMinutes)
    }

    /**
     * [deliverEarly] for a batch already known to be due at [dueAtMillis] (a held row's
     * heldUntil, which Keep holding may have moved past the batch after heldSince).
     */
    fun deliverEarlyAt(
        event: BreakpointEvent,
        dueAtMillis: Long,
        nowMillis: Long,
        maxDelayMinutes: Int = DEFAULT_MAX_DELAY_MINUTES,
    ): BreakpointDecision {
        if (nowMillis < dueAtMillis) return BreakpointDecision(false, "before-batch")
        return when (event) {
            BreakpointEvent.ScreenOff -> BreakpointDecision(true, "breakpoint-screen-off")
            BreakpointEvent.AppSwitch -> BreakpointDecision(true, "breakpoint-app-switch")
            BreakpointEvent.Tick -> when {
                maxDelayMinutes <= 0 -> BreakpointDecision(true, "batch-due")
                nowMillis >= deferralDeadline(dueAtMillis, maxDelayMinutes) -> BreakpointDecision(true, "max-delay")
                else -> BreakpointDecision(false, "deferred-awaiting-breakpoint")
            }
        }
    }

    /** The latest moment a batch due at [dueAtMillis] may be delivered. */
    fun deferralDeadline(dueAtMillis: Long, maxDelayMinutes: Int): Long =
        dueAtMillis + maxDelayMinutes.coerceAtLeast(0) * 60_000L

    /**
     * Parses a lane's batchTimesJson, a JSON array of "HH:mm" strings. Invalid entries are
     * skipped and malformed input yields an empty list (callers fall back to defaults).
     */
    fun parseBatchTimes(json: String?): List<LocalTime> {
        val body = json?.trim() ?: return emptyList()
        if (!body.startsWith("[") || !body.endsWith("]")) return emptyList()
        return body.substring(1, body.length - 1)
            .split(',')
            .mapNotNull { raw ->
                val s = raw.trim()
                if (s.length < 2 || !s.startsWith("\"") || !s.endsWith("\"")) return@mapNotNull null
                parseTime(s.substring(1, s.length - 1))
            }
            .distinct()
            .sorted()
    }

    /** "HH:mm" (or "H:mm") to [LocalTime]; null when invalid. */
    fun parseTime(value: String): LocalTime? = try {
        val v = value.trim()
        LocalTime.parse(if (v.length == 4) "0$v" else v, HH_MM)
    } catch (_: DateTimeParseException) {
        null
    }

    fun formatTime(time: LocalTime): String = time.format(HH_MM)

    /** Serialises [times] as the batchTimesJson array, sorted and de-duplicated. */
    fun toJson(times: List<LocalTime>): String =
        times.map { it.withSecond(0).withNano(0) }.distinct().sorted()
            .joinToString(prefix = "[", postfix = "]", separator = ",") { "\"${formatTime(it)}\"" }
}
