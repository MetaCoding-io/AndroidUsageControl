package com.usagecontrol.service.notification

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Bundle
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import com.usagecontrol.core.common.SnoozeLink
import com.usagecontrol.core.database.entity.NotificationEntity
import com.usagecontrol.core.model.Lane
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Posts Doorman mirrors (R014, D011): a re-post of a cancelled original on the lane's own
 * channel/group, tinted with the lane colour, carrying the original's icon and app label,
 * opening the original's cached content intent and proxying RemoteInput replies through
 * [MirrorActionReceiver]. Never called for Instant or ongoing/live notifications.
 */
@Singleton
class MirrorPoster @Inject constructor(
    @ApplicationContext private val context: Context,
    private val iconStore: IconStore,
    private val pendingIntentCache: PendingIntentCache,
) {
    private val manager: NotificationManager?
        get() = context.getSystemService(NotificationManager::class.java)

    /**
     * Creates or updates one LOW-importance channel per mirrored lane (Quiet/Digest/Batched)
     * under the "Doorman lanes" group and deletes channels of lanes that were removed or are
     * no longer mirrored. Returns the number of channels ensured.
     */
    fun ensureLaneChannels(lanes: List<Lane>): Int {
        val nm = manager ?: return 0
        nm.createNotificationChannelGroup(
            NotificationChannelGroup(MirrorMapping.CHANNEL_GROUP_ID, MirrorMapping.CHANNEL_GROUP_NAME),
        )
        val mirrored = MirrorMapping.mirroredLanes(lanes)
        mirrored.forEach { createChannel(nm, it) }
        val batched = BatchSummaryMapping.batchedLanes(lanes)
        batched.forEach { createBatchChannel(nm, it) }
        val existing = nm.notificationChannels.map { it.id }
        val stale = MirrorMapping.staleChannels(existing, lanes) + BatchSummaryMapping.staleBatchChannels(existing, lanes)
        stale.forEach(nm::deleteNotificationChannel)
        Log.i(TAG, "channels ensured=${mirrored.map { it.id }} batch=${batched.map { it.id }} deleted=$stale")
        return mirrored.size
    }

    /**
     * Creates [lane]'s batch summary channel when missing and returns its id; null when the
     * lane does not batch or there is no NotificationManager.
     */
    fun ensureBatchChannel(lane: Lane): String? {
        val nm = manager ?: return null
        val channelId = BatchSummaryMapping.channelIdFor(lane.id)
        if (nm.getNotificationChannel(channelId) == null) {
            nm.createNotificationChannelGroup(
                NotificationChannelGroup(MirrorMapping.CHANNEL_GROUP_ID, MirrorMapping.CHANNEL_GROUP_NAME),
            )
            createBatchChannel(nm, lane)
        }
        return channelId
    }

    /**
     * Posts (or replaces) the mirror for [entity] in [lane]. [original] is the live
     * StatusBarNotification when mirroring at capture time and null when restoring an
     * archived row. Returns the mirror notification id, or null when Doorman cannot post
     * (notifications disabled, lane not mirrorable, or the post was rejected).
     */
    fun post(entity: NotificationEntity, lane: Lane, original: StatusBarNotification?, silent: Boolean = true): Int? {
        val importance = MirrorMapping.channelImportance(lane.policy)
        if (importance == null) {
            Log.w(TAG, "post skipped row=${entity.id}: lane ${lane.id} (${lane.policy}) is not mirrorable")
            return null
        }
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            Log.w(TAG, "post skipped row=${entity.id}: notifications disabled for Doorman")
            return null
        }
        val nm = manager ?: return null
        val channelId = MirrorMapping.channelIdFor(lane.id)
        if (nm.getNotificationChannel(channelId) == null) {
            nm.createNotificationChannelGroup(
                NotificationChannelGroup(MirrorMapping.CHANNEL_GROUP_ID, MirrorMapping.CHANNEL_GROUP_NAME),
            )
            createChannel(nm, lane)
        }

        val sourceKey = entity.key ?: "row:${entity.id}"
        val mirrorId = MirrorMapping.mirrorIdFor(sourceKey)
        val groupKey = MirrorMapping.groupKeyFor(lane.id)
        val largeIcon = iconStore.loadBitmap(entity.largeIconPath) ?: iconStore.loadBitmap(entity.smallIconPath)
        val smallIcon = iconStore.loadBitmap(entity.smallIconPath)?.let(Icon::createWithBitmap)
            ?: Icon.createWithResource(context, FALLBACK_SMALL_ICON)

        val builder = original?.notification?.let { recover(it) } ?: freshBuilder(entity, original?.notification, channelId)
        builder
            .setChannelId(channelId)
            .setSmallIcon(smallIcon)
            .setLargeIcon(largeIcon)
            .setColor(lane.colorArgb)
            .setColorized(false)
            .setSubText(MirrorMapping.subTextFor(entity.appName, entity.subText))
            .setGroup(groupKey)
            .setGroupSummary(false)
            .setWhen(entity.whenMs.takeIf { it > 0 } ?: entity.timestamp)
            .setShowWhen(true)
            .setOngoing(false)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentIntentFor(entity, original, mirrorId))
            .setDeleteIntent(null)
            .setFullScreenIntent(null, false)
            .setShortcutId(null)
            .setLocusId(null)
            .setBubbleMetadata(null)
            .setCustomContentView(null)
            .setCustomBigContentView(null)
            .setCustomHeadsUpContentView(null)
            .setActions(*withSnooze(mirrorActions(entity, original, mirrorId, sourceKey), entity, mirrorId).toTypedArray())
            .addExtras(Bundle().apply {
                putString(MirrorMapping.EXTRA_SOURCE_KEY, sourceKey)
                putLong(MirrorMapping.EXTRA_SOURCE_ROW_ID, entity.id)
                putLong(MirrorMapping.EXTRA_LANE_ID, lane.id)
            })
        if (silent) builder.setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)

        return try {
            nm.notify(mirrorId, builder.build())
            postSummary(nm, lane, channelId, groupKey, smallIcon, silent)
            Log.i(
                TAG,
                "posted mirror id=$mirrorId row=${entity.id} pkg=${entity.packageName} channel=$channelId " +
                    "recovered=${original != null} silent=$silent",
            )
            mirrorId
        } catch (e: SecurityException) {
            Log.w(TAG, "mirror post denied row=${entity.id} channel=$channelId", e)
            null
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "mirror post rejected row=${entity.id} channel=$channelId", e)
            null
        }
    }

    fun cancel(mirrorId: Int) {
        NotificationManagerCompat.from(context).cancel(mirrorId)
    }

    /** Cancels lane group summaries with no mirror left under them. Returns how many were cancelled. */
    fun pruneEmptySummaries(): Int {
        val nm = manager ?: return 0
        val active = try {
            nm.activeNotifications.orEmpty()
        } catch (e: Exception) {
            Log.w(TAG, "pruneEmptySummaries: cannot read active notifications", e)
            return 0
        }
        val liveGroups = active.filter { MirrorMapping.isMirrorId(it.id) }.mapNotNull { it.notification.group }.toSet()
        val empty = active.filter {
            !MirrorMapping.isMirrorId(it.id) &&
                MirrorMapping.isMirrorChannel(it.notification.channelId) &&
                it.notification.group !in liveGroups
        }
        empty.forEach { nm.cancel(it.id) }
        if (empty.isNotEmpty()) Log.d(TAG, "pruned ${empty.size} empty lane summaries")
        return empty.size
    }

    /**
     * Updates a shown mirror after a reply was forwarded: shows the sent text as remote
     * input history (or nothing on failure) so the reply spinner stops.
     */
    fun markReplied(mirrorId: Int, replyText: CharSequence?) {
        val nm = manager ?: return
        val active = try {
            nm.activeNotifications.firstOrNull { it.id == mirrorId }
        } catch (e: Exception) {
            Log.w(TAG, "markReplied: cannot read active notifications", e)
            null
        } ?: return
        val builder = Notification.Builder.recoverBuilder(context, active.notification)
            .setOnlyAlertOnce(true)
        if (replyText != null) builder.setRemoteInputHistory(arrayOf(replyText))
        try {
            nm.notify(mirrorId, builder.build())
        } catch (e: RuntimeException) {
            Log.w(TAG, "markReplied: update failed id=$mirrorId", e)
        }
    }

    // -- builders --

    /** Recovers the original's builder (style, text, people); null when the original cannot be recovered. */
    private fun recover(original: Notification): Notification.Builder? = try {
        Notification.Builder.recoverBuilder(context, original)
    } catch (e: RuntimeException) {
        Log.w(TAG, "recoverBuilder failed; building mirror from stored fields", e)
        null
    }

    private fun freshBuilder(entity: NotificationEntity, original: Notification?, channelId: String): Notification.Builder {
        val builder = Notification.Builder(context, channelId)
            .setContentTitle(entity.title)
            .setContentText(entity.text)
            .setStyle(Notification.BigTextStyle().bigText(entity.text))
            .setCategory(entity.category)
        original?.extras?.let { extras ->
            val copied = Bundle()
            MirrorMapping.extrasToCopy(extras.keySet()).forEach { key -> copyExtra(extras, copied, key) }
            builder.addExtras(copied)
        }
        return builder
    }

    @Suppress("DEPRECATION")
    private fun copyExtra(from: Bundle, to: Bundle, key: String) {
        when (val value = from.get(key)) {
            is CharSequence -> to.putCharSequence(key, value)
            is Boolean -> to.putBoolean(key, value)
            is String -> to.putString(key, value)
            is Array<*> -> if (value.isArrayOf<android.os.Parcelable>()) {
                to.putParcelableArray(key, value.filterIsInstance<android.os.Parcelable>().toTypedArray())
            } else if (value.isArrayOf<CharSequence>()) {
                to.putCharSequenceArray(key, value.filterIsInstance<CharSequence>().toTypedArray())
            }
            is android.os.Parcelable -> to.putParcelable(key, value)
        }
    }

    /** Cached original content intent, else the live original's, else the app's launch intent. */
    private fun contentIntentFor(entity: NotificationEntity, original: StatusBarNotification?, mirrorId: Int): PendingIntent? {
        entity.key?.let { pendingIntentCache.contentIntent(it) }?.let { return it }
        original?.notification?.contentIntent?.let { return it }
        val launch = context.packageManager.getLaunchIntentForPackage(entity.packageName) ?: run {
            Log.w(TAG, "no content intent or launch intent for ${entity.packageName}; mirror row=${entity.id} opens nothing")
            return null
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(
            context,
            mirrorId,
            launch,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    /**
     * The original's plain actions pass through (their PendingIntents still target the app);
     * its reply action is replaced by a Doorman action with matching RemoteInput keys that
     * forwards through [MirrorActionReceiver]. Other RemoteInput actions are dropped.
     */
    private fun mirrorActions(
        entity: NotificationEntity,
        original: StatusBarNotification?,
        mirrorId: Int,
        sourceKey: String,
    ): List<Notification.Action> {
        val raw = original?.notification?.actions.orEmpty()
        if (raw.isEmpty()) return emptyList()
        val infos = raw.mapIndexedNotNull { index, action ->
            action?.let {
                MirrorMapping.ActionInfo(index, it.remoteInputs.orEmpty().map(RemoteInput::getResultKey), it.semanticAction)
            }
        }
        val reply = MirrorMapping.replyAction(infos)
        val result = mutableListOf<Notification.Action>()
        infos.forEach { info ->
            val action = raw[info.index] ?: return@forEach
            when {
                info.index == reply?.index -> proxyReply(entity, action, info, mirrorId, sourceKey)?.let(result::add)
                info.remoteInputKeys.isEmpty() && action.actionIntent != null -> result += action
            }
        }
        return result.take(MAX_ACTIONS)
    }

    /**
     * Adds Doorman's Snooze action (R015) after the original's actions, keeping within
     * [MAX_ACTIONS]: it opens the Snooze picker for the source row.
     */
    private fun withSnooze(actions: List<Notification.Action>, entity: NotificationEntity, mirrorId: Int): List<Notification.Action> {
        if (entity.id <= 0) return actions
        val intent = Intent(Intent.ACTION_VIEW, SnoozeLink.uri(entity.id))
            .setPackage(context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY)
        val pending = PendingIntent.getActivity(
            context,
            SnoozeMapping.actionRequestCode(mirrorId),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val snooze = Notification.Action.Builder(null as Icon?, SNOOZE_LABEL, pending).build()
        return actions.take(MAX_ACTIONS - 1) + snooze
    }

    private fun proxyReply(
        entity: NotificationEntity,
        action: Notification.Action,
        info: MirrorMapping.ActionInfo,
        mirrorId: Int,
        sourceKey: String,
    ): Notification.Action? {
        val target = action.actionIntent ?: pendingIntentCache.actionIntent(sourceKey, info.index)
        if (target == null) {
            Log.w(TAG, "reply action for row=${entity.id} has no PendingIntent; not proxied")
            return null
        }
        val intent = MirrorActionReceiver.replyIntent(
            context = context,
            sourceKey = sourceKey,
            rowId = entity.id,
            mirrorId = mirrorId,
            actionIndex = info.index,
            resultKeys = info.remoteInputKeys,
            target = target,
        )
        // RemoteInput results are filled in by the system, so this PendingIntent must be mutable;
        // it is explicit (component set) and the receiver is not exported.
        val pending = PendingIntent.getBroadcast(
            context,
            MirrorMapping.replyRequestCode(mirrorId, info.index),
            intent,
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = Notification.Action.Builder(null as Icon?, action.title ?: "Reply", pending)
            .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
            .setAllowGeneratedReplies(action.allowGeneratedReplies)
        action.remoteInputs.orEmpty().forEach { input ->
            val copy = RemoteInput.Builder(input.resultKey)
                .setLabel(input.label)
                .setChoices(input.choices)
                .setAllowFreeFormInput(input.allowFreeFormInput || input.choices.isNullOrEmpty())
                .addExtras(input.extras)
            input.allowedDataTypes.orEmpty().forEach { type -> copy.setAllowDataType(type, true) }
            builder.addRemoteInput(copy.build())
        }
        return builder.build()
    }

    private fun postSummary(
        nm: NotificationManager,
        lane: Lane,
        channelId: String,
        groupKey: String,
        smallIcon: Icon,
        silent: Boolean,
    ) {
        val summary = Notification.Builder(context, channelId)
            .setSmallIcon(smallIcon)
            .setColor(lane.colorArgb)
            .setContentTitle(lane.name)
            .setSubText(lane.name)
            .setGroup(groupKey)
            .setGroupSummary(true)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
        if (silent) summary.setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN)
        nm.notify(MirrorMapping.summaryIdFor(lane.id), summary.build())
    }

    /** One DEFAULT-importance channel per Batched lane: the batch summary is the moment it lands. */
    private fun createBatchChannel(nm: NotificationManager, lane: Lane) {
        val channel = NotificationChannel(
            BatchSummaryMapping.channelIdFor(lane.id),
            "${lane.name} batches",
            BatchSummaryMapping.IMPORTANCE_DEFAULT,
        ).apply {
            group = MirrorMapping.CHANNEL_GROUP_ID
            description = "Doorman batch summaries for the ${lane.name} lane"
            setShowBadge(true)
            lightColor = lane.colorArgb
        }
        nm.createNotificationChannel(channel)
    }

    private fun createChannel(nm: NotificationManager, lane: Lane) {
        val importance = MirrorMapping.channelImportance(lane.policy) ?: return
        val channel = NotificationChannel(MirrorMapping.channelIdFor(lane.id), lane.name, importance).apply {
            group = MirrorMapping.CHANNEL_GROUP_ID
            description = "Doorman mirrors for the ${lane.name} lane"
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
            lightColor = lane.colorArgb
        }
        nm.createNotificationChannel(channel)
    }

    companion object {
        private const val TAG = "Mirror"
        private const val MAX_ACTIONS = 3
        private const val SNOOZE_LABEL = "Snooze"
        private val FALLBACK_SMALL_ICON = android.R.drawable.stat_notify_chat
    }
}
