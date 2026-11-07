package com.usagecontrol.service.notification

import com.usagecontrol.core.model.Lane
import com.usagecontrol.core.model.LanePolicy

/**
 * Pure lifecycle rules for mirrored notifications in [NotificationCaptureService],
 * [MirrorDecayWorker] and restore (R014, D011); JVM-testable without a device.
 */
object MirrorLifecycle {

    /** Mirror states (MirrorState names) whose Doorman mirror is currently shown. */
    val SHOWN_STATES = setOf("MIRRORED", "RESTORED", "DELIVERED")

    /** Mirror state of a row held for its Batched lane's next batch (original cancelled, no mirror yet). */
    const val HELD_STATE = "HELD"

    /** removalReason recorded on a source row whose mirror decayed. */
    const val REASON_DECAYED = "DECAYED"

    /** Removal reasons that mean the user acted on a notification (swipe, clear all, tap). */
    private val USER_REASONS = setOf("CLICK", "CANCEL", "CANCEL_ALL")

    private val LISTENER_REASONS = setOf("LISTENER_CANCEL", "LISTENER_CANCEL_ALL")

    /** What to do when a captured (non-Doorman) notification leaves the shade. */
    enum class SourceRemoval {
        /**
         * Doorman cancelled it to show a mirror instead, or to hold it for a Batched lane;
         * the row stays live until the mirror goes (or the batch is delivered).
         */
        KEEP_AS_MIRROR,

        /** Doorman cancelled it for a Blocked lane: record removal, but not as a user dismissal. */
        RECORD_BLOCKED,

        /** Any other removal: record it as before (user dismissal, app cancel, ...). */
        RECORD_REMOVED,
    }

    fun sourceRemoval(reasonName: String, mirrorState: String?): SourceRemoval = when {
        reasonName !in LISTENER_REASONS -> SourceRemoval.RECORD_REMOVED
        mirrorState in SHOWN_STATES || mirrorState == HELD_STATE || mirrorState == SnoozeMapping.SNOOZED_STATE -> SourceRemoval.KEEP_AS_MIRROR
        mirrorState == "BLOCKED" -> SourceRemoval.RECORD_BLOCKED
        else -> SourceRemoval.RECORD_REMOVED
    }

    /**
     * True for Doorman's own mirror posts (mirrors and lane summaries on a doorman_lane_
     * channel, batch summaries on a doorman_batch_ channel). The capture service must never capture or re-mirror these (loop guard).
     */
    fun isOwnMirrorPost(packageName: String, channelId: String?, ownPackage: String): Boolean =
        packageName == ownPackage &&
            (MirrorMapping.isMirrorChannel(channelId) || BatchSummaryMapping.isBatchChannel(channelId))

    /**
     * True when the removal of a Doorman mirror should be recorded on its source row:
     * only user actions count. Doorman's own cancels (decay, replacement, pass-through
     * after a re-route) arrive as APP_CANCEL and are already tracked by their caller.
     */
    fun isUserMirrorRemoval(notificationId: Int, reasonName: String): Boolean =
        MirrorMapping.isMirrorId(notificationId) && reasonName in USER_REASONS

    /**
     * Lane a restored row is mirrored into: its own lane when that lane is mirrorable,
     * else the first mirrorable lane by sort order with a Quiet policy, else any mirrorable
     * lane. Null when no lane can carry a mirror.
     */
    fun restoreLane(laneId: Long?, lanes: List<Lane>): Lane? {
        val mirrorable = MirrorMapping.mirroredLanes(lanes)
        return mirrorable.firstOrNull { it.id == laneId }
            ?: mirrorable.firstOrNull { it.policy == LanePolicy.Quiet }
            ?: mirrorable.firstOrNull()
    }

    /** Delay until the next one-off decay pass, never negative; null when nothing is pending. */
    fun decayDelayMs(nextDecayAt: Long?, now: Long): Long? =
        nextDecayAt?.let { (it - now).coerceAtLeast(0L) }
}
