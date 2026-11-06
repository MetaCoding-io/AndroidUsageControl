package com.usagecontrol.service.notification

import android.app.Notification
import com.usagecontrol.core.model.Lane
import com.usagecontrol.core.model.LanePolicy
import com.usagecontrol.core.rules.MirrorPolicy

/**
 * Pure mirror decisions for [MirrorPoster] and [MirrorActionReceiver] (R014, D011);
 * JVM-testable without a device. Android constants used here are compile-time inlined.
 */
object MirrorMapping {

    /** Channel group holding every per-lane mirror channel. */
    const val CHANNEL_GROUP_ID = "doorman_lanes"
    const val CHANNEL_GROUP_NAME = "Doorman lanes"

    /** Mirror ids live in their own range, disjoint from Screener prompt ids (0x5C00_0000+). */
    const val MIRROR_ID_BASE = 0x4D00_0000
    const val MIRROR_ID_RANGE = 10_000_000

    /** One group summary per lane, below the mirror id range. */
    const val SUMMARY_ID_BASE = 0x4C00_0000

    /** Notification.IMPORTANCE_LOW: shown in the shade, no sound or heads-up. */
    const val IMPORTANCE_LOW = 2

    /** Extras stamped on every mirror so the listener can trace it back to its source. */
    const val EXTRA_SOURCE_KEY = "doorman.mirror.sourceKey"
    const val EXTRA_SOURCE_ROW_ID = "doorman.mirror.sourceRowId"
    const val EXTRA_LANE_ID = "doorman.mirror.laneId"

    /**
     * Allow-list of content extras carried from the original onto a mirror built without
     * recoverBuilder (restore, or when recovery fails). App-private extras, remote views,
     * media sessions and builder metadata are deliberately left behind.
     */
    @Suppress("DEPRECATION") // EXTRA_SELF_DISPLAY_NAME: still set by pre-P MessagingStyle senders
    val COPYABLE_EXTRAS: List<String> = listOf(
        Notification.EXTRA_TITLE,
        Notification.EXTRA_TITLE_BIG,
        Notification.EXTRA_TEXT,
        Notification.EXTRA_BIG_TEXT,
        Notification.EXTRA_SUMMARY_TEXT,
        Notification.EXTRA_INFO_TEXT,
        Notification.EXTRA_TEXT_LINES,
        Notification.EXTRA_MESSAGES,
        Notification.EXTRA_HISTORIC_MESSAGES,
        Notification.EXTRA_CONVERSATION_TITLE,
        Notification.EXTRA_IS_GROUP_CONVERSATION,
        Notification.EXTRA_SELF_DISPLAY_NAME,
        Notification.EXTRA_MESSAGING_PERSON,
        Notification.EXTRA_TEMPLATE,
        Notification.EXTRA_SHOW_WHEN,
    )

    /** Which of [keys] (an original's extras keySet) a mirror copies, in allow-list order. */
    fun extrasToCopy(keys: Set<String>): List<String> = COPYABLE_EXTRAS.filter { it in keys }

    /** Stable, non-negative id per source key so an updated original replaces its mirror. */
    fun mirrorIdFor(sourceKey: String): Int =
        MIRROR_ID_BASE + Math.floorMod(sourceKey.hashCode(), MIRROR_ID_RANGE)

    fun isMirrorId(id: Int): Boolean = id in MIRROR_ID_BASE until MIRROR_ID_BASE + MIRROR_ID_RANGE

    fun summaryIdFor(laneId: Long): Int = SUMMARY_ID_BASE + Math.floorMod(laneId, 1_000_000L).toInt()

    fun channelIdFor(laneId: Long): String = MirrorPolicy.channelIdFor(laneId)

    fun groupKeyFor(laneId: Long): String = MirrorPolicy.groupKeyFor(laneId)

    /** True for Doorman's own per-lane mirror channels. */
    fun isMirrorChannel(channelId: String?): Boolean =
        channelId != null && channelId.startsWith(MirrorPolicy.CHANNEL_PREFIX) &&
            laneIdFromChannel(channelId) != null

    /** The lane id encoded in a mirror channel id, or null when [channelId] is not one. */
    fun laneIdFromChannel(channelId: String?): Long? =
        channelId?.takeIf { it.startsWith(MirrorPolicy.CHANNEL_PREFIX) }
            ?.removePrefix(MirrorPolicy.CHANNEL_PREFIX)
            ?.toLongOrNull()
            ?.takeIf { it > 0 }

    /**
     * Channel importance for a lane's mirror channel, or null when the lane never gets a
     * channel: Instant is never mirrored (D011) and Blocked is never re-posted.
     */
    fun channelImportance(policy: LanePolicy): Int? = when (policy) {
        LanePolicy.Quiet, LanePolicy.Digest, LanePolicy.Batched -> IMPORTANCE_LOW
        LanePolicy.Instant, LanePolicy.Blocked -> null
    }

    /** Lanes that need a mirror channel, by sortOrder. */
    fun mirroredLanes(lanes: List<Lane>): List<Lane> =
        lanes.filter { channelImportance(it.policy) != null }.sortedWith(compareBy({ it.sortOrder }, { it.id }))

    /** Channel ids under [CHANNEL_GROUP_ID] that no longer belong to a mirrored lane and can be deleted. */
    fun staleChannels(existingChannelIds: Collection<String>, lanes: List<Lane>): List<String> {
        val wanted = mirroredLanes(lanes).map { channelIdFor(it.id) }.toSet()
        return existingChannelIds.filter { isMirrorChannel(it) && it !in wanted }
    }

    /** Mirror sub-text: the source app label, so a mirror never reads as Doorman's own alert. */
    fun subTextFor(appName: String, originalSubText: String?): String =
        originalSubText?.takeIf { it.isNotBlank() && it != appName }?.let { "$appName · $it" } ?: appName

    /** An original action as seen by mirror mapping: raw index into Notification.actions. */
    data class ActionInfo(
        val index: Int,
        val remoteInputKeys: List<String>,
        val semanticAction: Int,
    )

    /**
     * The original action a mirror proxies for reply: the first SEMANTIC_ACTION_REPLY action
     * with a RemoteInput, else the first action with any RemoteInput; null when none.
     */
    fun replyAction(actions: List<ActionInfo>): ActionInfo? {
        val withInput = actions.filter { it.remoteInputKeys.isNotEmpty() }
        return withInput.firstOrNull { it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY }
            ?: withInput.firstOrNull()
    }

    /** Distinct broadcast request code per (mirror, action) so reply intents are not collapsed. */
    fun replyRequestCode(mirrorId: Int, actionIndex: Int): Int = mirrorId * 31 + actionIndex
}
