package com.usagecontrol.service.notification

import com.usagecontrol.core.model.Lane
import com.usagecontrol.core.model.LanePolicy
import com.usagecontrol.core.rules.BatchSchedulePolicy
import com.usagecontrol.core.rules.BreakpointEvent

/** A held notification as shown in a batch summary line. */
data class HeldItem(
    val appName: String,
    val title: String?,
    val text: String?,
)

/** The three actions on a batch summary, in display order. */
enum class BatchAction(val label: String, val intentAction: String) {
    OPEN("Open", "com.usagecontrol.action.BATCH_OPEN"),
    DELIVER_ALL("Deliver all", "com.usagecontrol.action.BATCH_DELIVER_ALL"),
    KEEP_HOLDING("Keep holding", "com.usagecontrol.action.BATCH_KEEP_HOLDING"),
    ;

    companion object {
        fun fromIntentAction(action: String?): BatchAction? = entries.firstOrNull { it.intentAction == action }
    }
}

/** Content of one lane's batch summary notification. */
data class BatchSummary(
    val laneId: Long,
    val title: String,
    val text: String,
    /** InboxStyle lines, oldest first, at most [BatchSummaryMapping.MAX_LINES]. */
    val lines: List<String>,
    /** "+N more" when held items did not fit in [lines]; null otherwise. */
    val summaryText: String?,
    val count: Int,
    val actions: List<BatchAction>,
    val deepLink: String,
)

/** What a lane's batch alarm does when it fires. */
sealed interface TickOutcome {
    val reason: String

    /** Post the summary now. */
    data class Deliver(override val reason: String) : TickOutcome

    /** Due, but wait for a breakpoint (screen off) until [untilMillis], the max-delay bound. */
    data class Defer(val untilMillis: Long, override val reason: String) : TickOutcome

    /** Fired before the batch is due (inexact window, clock change): re-arm for [atMillis]. */
    data class NotDue(val atMillis: Long, override val reason: String = "not-due") : TickOutcome
}

/**
 * Pure batch-delivery decisions for [BatchScheduler], [BatchDelivery] and the batch
 * receivers (S03); JVM-testable without a device.
 */
object BatchSummaryMapping {

    /** Batch summaries alert (DEFAULT importance) on their own per-lane channel, apart from LOW mirrors. */
    const val CHANNEL_PREFIX = "doorman_batch_"
    const val IMPORTANCE_DEFAULT = 3

    /** One summary per lane, in a range disjoint from mirrors (0x4D...), lane summaries (0x4C...) and Screener (0x5C...). */
    const val SUMMARY_ID_BASE = 0x4B00_0000

    const val MAX_LINES = 5
    private const val MAX_LINE_CHARS = 80

    const val DEEP_LINK_SCHEME = "doorman"
    const val DEEP_LINK_HOST = "batch"

    fun channelIdFor(laneId: Long): String = "$CHANNEL_PREFIX$laneId"

    fun isBatchChannel(channelId: String?): Boolean = laneIdFromChannel(channelId) != null

    fun laneIdFromChannel(channelId: String?): Long? =
        channelId?.takeIf { it.startsWith(CHANNEL_PREFIX) }
            ?.removePrefix(CHANNEL_PREFIX)
            ?.toLongOrNull()
            ?.takeIf { it > 0 }

    fun summaryIdFor(laneId: Long): Int = SUMMARY_ID_BASE + Math.floorMod(laneId, 1_000_000L).toInt()

    /** Distinct PendingIntent request code per (lane, action) so summary actions are not collapsed. */
    fun requestCode(laneId: Long, action: BatchAction): Int =
        Math.floorMod(laneId, 1_000_000L).toInt() * 8 + action.ordinal

    /** Request code for a lane's batch alarm; one alarm per lane. */
    fun alarmRequestCode(laneId: Long): Int = Math.floorMod(laneId, 1_000_000L).toInt() * 8 + 7

    fun deepLinkFor(laneId: Long): String = "$DEEP_LINK_SCHEME://$DEEP_LINK_HOST/$laneId"

    /** Lane id from a doorman://batch/{laneId} link; null for anything else. */
    fun laneIdFromDeepLink(link: String?): Long? {
        val prefix = "$DEEP_LINK_SCHEME://$DEEP_LINK_HOST/"
        if (link == null || !link.startsWith(prefix)) return null
        return link.removePrefix(prefix).substringBefore('?').trimEnd('/').toLongOrNull()?.takeIf { it > 0 }
    }

    /** Lanes whose held notifications get a batch summary channel. */
    fun batchedLanes(lanes: List<Lane>): List<Lane> = lanes.filter { it.policy == LanePolicy.Batched }

    /** Batch channel ids that no longer belong to a Batched lane and can be deleted. */
    fun staleBatchChannels(existingChannelIds: Collection<String>, lanes: List<Lane>): List<String> {
        val wanted = batchedLanes(lanes).map { channelIdFor(it.id) }.toSet()
        return existingChannelIds.filter { isBatchChannel(it) && it !in wanted }
    }

    /** One InboxStyle line: "App: Title — text", skipping blank parts, capped at [MAX_LINE_CHARS]. */
    fun lineFor(item: HeldItem): String {
        val title = item.title?.trim()?.takeIf { it.isNotEmpty() }
        val text = item.text?.trim()?.replace(Regex("\\s+"), " ")?.takeIf { it.isNotEmpty() }
        val body = listOfNotNull(title, text).joinToString(" — ")
        val line = if (body.isEmpty()) item.appName else "${item.appName}: $body"
        return if (line.length <= MAX_LINE_CHARS) line else line.take(MAX_LINE_CHARS - 1).trimEnd() + "…"
    }

    /**
     * The summary for [items] held in a lane (oldest first), or null when nothing is held.
     * The title counts every item; the text names up to three distinct apps.
     */
    fun build(laneId: Long, laneName: String, items: List<HeldItem>): BatchSummary? {
        if (items.isEmpty()) return null
        val count = items.size
        val apps = items.map { it.appName }.distinct()
        val appText = when {
            apps.size <= 3 -> apps.joinToString(", ")
            else -> apps.take(3).joinToString(", ") + " +${apps.size - 3}"
        }
        val lines = items.take(MAX_LINES).map(::lineFor)
        val more = count - lines.size
        return BatchSummary(
            laneId = laneId,
            title = "$laneName · $count held",
            text = "From $appText",
            lines = lines,
            summaryText = if (more > 0) "+$more more" else null,
            count = count,
            actions = BatchAction.entries.toList(),
            deepLink = deepLinkFor(laneId),
        )
    }

    /**
     * What a lane's alarm does at [nowMillis] for a batch due at [dueAtMillis]. A screen that
     * is already off counts as a breakpoint, so the batch lands immediately; otherwise it
     * waits for screen-off until the max-delay bound, which the next alarm enforces.
     */
    fun tickOutcome(
        dueAtMillis: Long,
        nowMillis: Long,
        screenInteractive: Boolean,
        maxDelayMinutes: Int = BatchSchedulePolicy.DEFAULT_MAX_DELAY_MINUTES,
    ): TickOutcome {
        if (nowMillis < dueAtMillis) return TickOutcome.NotDue(dueAtMillis)
        val event = if (screenInteractive) BreakpointEvent.Tick else BreakpointEvent.ScreenOff
        val decision = BatchSchedulePolicy.deliverEarlyAt(event, dueAtMillis, nowMillis, maxDelayMinutes)
        return if (decision.deliver) {
            TickOutcome.Deliver(decision.reason)
        } else {
            TickOutcome.Defer(BatchSchedulePolicy.deferralDeadline(dueAtMillis, maxDelayMinutes), decision.reason)
        }
    }

    /**
     * When to arm a lane's alarm for held rows whose earliest delivery is [nextHeldUntil]:
     * that time while it is ahead; once due, the max-delay deadline (so arming again while a
     * due batch awaits a breakpoint never pushes it past the bound); never in the past.
     * Null when nothing is held.
     */
    fun alarmAt(
        nextHeldUntil: Long?,
        nowMillis: Long,
        maxDelayMinutes: Int = BatchSchedulePolicy.DEFAULT_MAX_DELAY_MINUTES,
    ): Long? {
        val due = nextHeldUntil ?: return null
        if (due > nowMillis) return due
        return BatchSchedulePolicy.deferralDeadline(due, maxDelayMinutes).coerceAtLeast(nowMillis)
    }
}
