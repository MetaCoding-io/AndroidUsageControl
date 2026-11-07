package com.usagecontrol.service.notification

import android.app.Notification
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.usagecontrol.core.common.AppNameResolver
import com.usagecontrol.core.database.LaneRepository
import com.usagecontrol.core.database.dao.LiveNotificationDao
import com.usagecontrol.core.database.dao.NotificationDao
import com.usagecontrol.core.database.entity.LiveNotificationEntity
import com.usagecontrol.core.database.entity.MirrorState
import com.usagecontrol.core.database.entity.NotificationEntity
import com.usagecontrol.core.model.ActionType
import com.usagecontrol.core.model.Lane
import com.usagecontrol.core.model.NotificationAction
import com.usagecontrol.core.model.Route
import com.usagecontrol.core.model.RulePillar
import com.usagecontrol.core.model.LanePolicy
import com.usagecontrol.core.rules.BatchSchedulePolicy
import com.usagecontrol.core.rules.BreakpointEvent
import com.usagecontrol.core.rules.EvaluationContext
import com.usagecontrol.core.rules.LaneInput
import com.usagecontrol.core.rules.LaneResolver
import com.usagecontrol.core.rules.MirrorDecision
import com.usagecontrol.core.rules.MirrorPolicy
import com.usagecontrol.core.rules.Resolution
import com.usagecontrol.core.rules.ProvisionalLaneClassifier
import com.usagecontrol.core.rules.RuleEngine
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZoneId
import javax.inject.Inject

/**
 * Captures notifications into history (keyed by StatusBarNotification key, one row per
 * key with an update count and removal reason) and keeps ongoing / FGS / media
 * notifications in the live table instead.
 *
 * All callbacks are applied on a single-threaded dispatcher so a post, its updates and
 * its removal always hit the database in arrival order.
 */
@AndroidEntryPoint
class NotificationCaptureService : NotificationListenerService() {

    @Inject lateinit var notificationDao: NotificationDao
    @Inject lateinit var liveNotificationDao: LiveNotificationDao
    @Inject lateinit var ruleEngine: RuleEngine
    @Inject lateinit var iconStore: IconStore
    @Inject lateinit var pendingIntentCache: PendingIntentCache
    @Inject lateinit var laneRepository: LaneRepository
    @Inject lateinit var screenerNotifier: ScreenerNotifier
    @Inject lateinit var mirrorPoster: MirrorPoster
    @Inject lateinit var batchScheduler: BatchScheduler
    @Inject lateinit var batchDelivery: BatchDelivery
    @Inject lateinit var mirrorSnoozer: MirrorSnoozer

    /** Screen-off is the batching breakpoint: a due batch lands when the phone is put down. */
    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_SCREEN_OFF) return
            scope.launch { batchDelivery.onBreakpoint(BreakpointEvent.ScreenOff) }
        }
    }
    private var screenOffRegistered = false

    private val errorHandler = CoroutineExceptionHandler { _, e ->
        Log.e(TAG, "capture failed", e)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1) + errorHandler)

    override fun onNotificationPosted(sbn: StatusBarNotification, rankingMap: RankingMap?) {
        scope.launch { handlePosted(sbn, rankingMap, applyRules = true) }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification, rankingMap: RankingMap?, reason: Int) {
        scope.launch { handleRemoved(sbn, reason) }
    }

    override fun onCreate() {
        super.onCreate()
        try {
            ContextCompat.registerReceiver(
                this, screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            screenOffRegistered = true
        } catch (e: RuntimeException) {
            Log.w(BATCH_TAG, "screen-off breakpoint not registered; batches land at max-delay", e)
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        scope.launch { reconcile() }
        // Alarms are lost on force-stop and update; the listener rebinding is the first chance to re-arm.
        scope.launch { batchScheduler.rescheduleAll("listener-connected", recomputeTimes = false) }
        scope.launch { mirrorSnoozer.rescheduleAll("listener-connected") }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        if (instance === this) instance = null
        // PendingIntents from a previous binding may be stale; reconcile re-caches on reconnect.
        scope.launch {
            val cleared = pendingIntentCache.size
            pendingIntentCache.clear()
            Log.i(TAG, "disconnected: cleared $cleared cached intents")
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) instance = null
        if (screenOffRegistered) {
            try {
                unregisterReceiver(screenOffReceiver)
            } catch (_: IllegalArgumentException) {
                // Already unregistered.
            }
            screenOffRegistered = false
        }
        scope.cancel()
    }

    // -- handlers (run on the serial dispatcher) --

    private suspend fun handlePosted(sbn: StatusBarNotification, rankingMap: RankingMap?, applyRules: Boolean) {
        val notification = sbn.notification ?: return
        val key = sbn.key
        if (ScreenerMapping.isOwnScreenerPost(sbn.packageName, notification.channelId, packageName)) return
        if (DigestMapping.isOwnDigestPost(sbn.packageName, notification.channelId, packageName)) return
        // Loop guard: Doorman's own mirrors and lane summaries are never captured or re-mirrored.
        if (MirrorLifecycle.isOwnMirrorPost(sbn.packageName, notification.channelId, packageName)) return

        cacheIntents(key, notification)

        if (isLive(notification)) {
            liveNotificationDao.upsert(buildLive(sbn, notification))
            Log.d(TAG, "live upsert key=$key pkg=${sbn.packageName}")
            return
        }
        // A notification that stopped being ongoing leaves the live table.
        liveNotificationDao.deleteByKey(key)

        val (built, laneInput) = buildEntity(sbn, notification, rankingMap)
        val personKey = Route.personKeyOf(built.shortcutId, built.title)
        val resolution = resolveLane(sbn.packageName, laneInput, personKey)
        val entity = if (resolution == null) built else built.copy(laneId = resolution.laneId)
        // Read before the upsert: an update must not count its own new post time as a recent delivery.
        val lastShown = if (applyRules && resolution != null) lastShownForSender(sbn.packageName, personKey) else null
        val recordId = notificationDao.upsertByKey(entity)
        val updateCount = notificationDao.getById(recordId)?.updateCount ?: 0
        Log.d(TAG, "posted key=$key id=$recordId updateCount=$updateCount lane=${entity.provisionalLane} laneId=${entity.laneId}")

        // Reconcile (applyRules = false) must not cancel what the user can already see.
        val autoDismissed = applyRules && applyDismissRules(sbn, entity, recordId)
        if (applyRules && !autoDismissed) applyMirrorPolicy(sbn, entity.copy(id = recordId), resolution, personKey, lastShown)
        if (resolution != null) maybeScreen(entity, resolution, personKey, interactive = applyRules)
    }

    /**
     * Mirrors, blocks or passes a just-posted notification by its lane (R014, D011). A mirror
     * is posted before the original is cancelled, so a failed mirror post leaves the original
     * in place instead of losing it.
     */
    private suspend fun applyMirrorPolicy(
        sbn: StatusBarNotification,
        entity: NotificationEntity,
        resolution: Resolution?,
        personKey: String?,
        lastShownForSender: Long?,
    ) {
        val lane = try {
            resolution?.let { laneRepository.getLane(it.laneId) }
        } catch (e: Exception) {
            Log.w(MIRROR_TAG, "lane lookup failed for row=${entity.id}; passing through", e)
            null
        }
        val previous = notificationDao.getById(entity.id)
        val decision = if (entity.isGroupSummary) {
            // Cancelling an app's group summary can take Instant children with it; leave it alone.
            MirrorDecision.Pass("group-summary")
        } else {
            MirrorPolicy.decide(
                lane = lane,
                isOngoingOrLive = sbn.isOngoing,
                isOwnPackage = sbn.packageName == packageName,
                breakthroughHit = lane != null && MirrorPolicy.breakthroughHit(
                    lane.breakthroughsJson, entity.title, entity.text, personKey,
                ),
                postTime = sbn.postTime,
                batchTimes = BatchSchedulePolicy.parseBatchTimes(lane?.batchTimesJson),
                zone = ZoneId.systemDefault(),
                lastDeliveredForSenderMillis = lastShownForSender,
            )
        }
        Log.i(MIRROR_TAG, "decision ${decisionName(decision)} reason=${decision.reason} row=${entity.id} pkg=${sbn.packageName} lane=${lane?.id}")

        when (decision) {
            is MirrorDecision.Pass -> {
                // Re-routed to Instant or hit a breakthrough on update: the original stays, so drop the old mirror.
                val oldMirror = previous?.mirrorId
                if (oldMirror != null && previous?.mirrorState in MirrorLifecycle.SHOWN_STATES) {
                    mirrorPoster.cancel(oldMirror)
                    notificationDao.setMirror(entity.id, oldMirror, MirrorState.NONE.name, null)
                    Log.i(MIRROR_TAG, "cancelled stale mirror id=$oldMirror row=${entity.id}: now ${decision.reason}")
                }
                // A held row whose update now passes (breakthrough, re-route) is shown as-is, not batched too.
                if (previous?.mirrorState == MirrorState.HELD.name || previous?.mirrorState == MirrorState.SNOOZED.name) {
                    notificationDao.setMirror(entity.id, null, MirrorState.NONE.name, null)
                    Log.i(BATCH_TAG, "released hold row=${entity.id}: now ${decision.reason}")
                }
            }
            is MirrorDecision.Block -> {
                notificationDao.setMirror(entity.id, null, MirrorState.BLOCKED.name, null)
                cancelOriginal(sbn.key)
                Log.i(MIRROR_TAG, "blocked row=${entity.id} key=${sbn.key}")
            }
            is MirrorDecision.Mirror -> {
                if (lane?.policy == LanePolicy.Batched) {
                    Log.i(BATCH_TAG, "deliver now row=${entity.id} lane=${lane.id} reason=${decision.reason} lastShown=$lastShownForSender")
                }
                postMirror(entity, lane ?: return, sbn, decision.silent, decision.decayAtMillis)
            }
            is MirrorDecision.Hold -> holdForBatch(entity, previous, sbn, decision)
        }
    }

    /**
     * Holds a Batched-lane notification for its next batch: HELD is persisted before the
     * original is cancelled (so the removal callback keeps the row live), then the lane's
     * alarm is armed. A failed hold write leaves the original in place.
     */
    private suspend fun holdForBatch(
        entity: NotificationEntity,
        previous: NotificationEntity?,
        sbn: StatusBarNotification,
        decision: MirrorDecision.Hold,
    ) {
        val updated = try {
            notificationDao.setHeld(entity.id, decision.deliverAtMillis)
        } catch (e: Exception) {
            Log.w(BATCH_TAG, "hold write failed row=${entity.id}; original left in place", e)
            return
        }
        if (updated == 0) {
            Log.w(BATCH_TAG, "hold row=${entity.id} not found; original left in place")
            return
        }
        // An update to a row that was mirrored (sender cooldown) replaces that mirror with the hold.
        val oldMirror = previous?.mirrorId
        if (oldMirror != null && previous?.mirrorState in MirrorLifecycle.SHOWN_STATES) mirrorPoster.cancel(oldMirror)
        cancelOriginal(sbn.key)
        Log.i(
            BATCH_TAG,
            "hold row=${entity.id} pkg=${sbn.packageName} lane=${decision.laneId} reason=${decision.reason} " +
                "deliverAt=${decision.deliverAtMillis}",
        )
        try {
            batchScheduler.ensureScheduled(decision.laneId, "hold")
        } catch (e: Exception) {
            Log.w(BATCH_TAG, "alarm scheduling failed lane=${decision.laneId}; listener reconnect/boot re-arms", e)
        }
    }

    /** When this sender was last shown (Batched sender cooldown); null when unknown or on error. */
    private suspend fun lastShownForSender(packageName: String, personKey: String?): Long? {
        if (personKey.isNullOrEmpty()) return null
        return try {
            notificationDao.lastDeliveredAtForSender(packageName, personKey)
        } catch (e: Exception) {
            Log.w(BATCH_TAG, "sender cooldown lookup failed pkg=$packageName; holding as usual", e)
            null
        }
    }

    private suspend fun postMirror(
        entity: NotificationEntity,
        lane: Lane,
        sbn: StatusBarNotification,
        silent: Boolean,
        decayAtMillis: Long?,
    ) {
        val mirrorId = mirrorPoster.post(entity, lane, sbn, silent = silent)
        if (mirrorId == null) {
            Log.w(MIRROR_TAG, "mirror post failed row=${entity.id}; original left in place")
            return
        }
        notificationDao.setMirror(entity.id, mirrorId, MirrorState.MIRRORED.name, decayAtMillis)
        cancelOriginal(sbn.key)
        if (decayAtMillis != null) scheduleDecay()
    }

    private fun cancelOriginal(key: String) {
        try {
            cancelNotification(key)
        } catch (e: Exception) {
            Log.w(MIRROR_TAG, "cancel original key=$key failed", e)
        }
    }

    private suspend fun scheduleDecay() {
        try {
            MirrorDecayWorker.scheduleNext(applicationContext, notificationDao.nextDecayAt())
        } catch (e: Exception) {
            Log.w(MIRROR_TAG, "decay scheduling failed; periodic pass will catch up", e)
        }
    }

    private fun decisionName(decision: MirrorDecision): String = when (decision) {
        is MirrorDecision.Pass -> "PASS"
        is MirrorDecision.Block -> "BLOCK"
        is MirrorDecision.Mirror -> "MIRROR"
        is MirrorDecision.Hold -> "HOLD"
    }

    /**
     * Resolves the lane for a post (person > channel > app route > category default).
     * A database failure files the row without a lane rather than dropping the capture.
     */
    private suspend fun resolveLane(packageName: String, input: LaneInput, personKey: String?): Resolution? = try {
        val resolution = LaneResolver.resolve(
            input = input,
            packageName = packageName,
            personKey = personKey,
            routes = laneRepository.getRoutesFor(packageName),
            lanes = laneRepository.getLanes(),
        )
        Log.d(LANES_TAG, "resolved pkg=$packageName lane=${resolution.laneId} source=${resolution.source} screen=${resolution.needsScreening}")
        resolution
    } catch (e: Exception) {
        Log.w(LANES_TAG, "lane resolution failed for pkg=$packageName; filing without lane", e)
        null
    }

    /** Posts the one-time Screener prompt for an unrouted sender (R014). */
    private suspend fun maybeScreen(
        entity: NotificationEntity,
        resolution: Resolution,
        personKey: String?,
        interactive: Boolean,
    ) {
        val screen = ScreenerMapping.shouldScreen(
            needsScreening = resolution.needsScreening,
            packageName = entity.packageName,
            ownPackage = packageName,
            isGroupSummary = entity.isGroupSummary,
            interactive = interactive,
        )
        if (!screen) return
        val target = ScreenerMapping.targetFor(entity.packageName, entity.isConversation, personKey)
        if (screenerNotifier.alreadyPrompted(target)) return
        try {
            screenerNotifier.post(
                target = target,
                appName = entity.appName,
                title = entity.title,
                text = entity.text,
                lanes = laneRepository.getLanes(),
                suggestedLaneId = resolution.laneId,
            )
        } catch (e: Exception) {
            Log.w(LANES_TAG, "screener post failed for ${target.dedupeKey}", e)
        }
    }

    private suspend fun handleRemoved(sbn: StatusBarNotification, reason: Int) {
        val key = sbn.key
        val reasonName = CaptureMapping.removalReasonName(reason)
        if (DigestMapping.isOwnDigestPost(sbn.packageName, sbn.notification?.channelId, packageName)) return
        if (MirrorLifecycle.isOwnMirrorPost(sbn.packageName, sbn.notification?.channelId, packageName)) {
            handleMirrorRemoved(sbn, reasonName)
            return
        }

        if (liveNotificationDao.deleteByKey(key) > 0) {
            pendingIntentCache.remove(key)
            Log.d(TAG, "live removed key=$key reason=$reasonName")
            return
        }
        val id = notificationDao.findIdByKey(key)
        if (id == null) {
            pendingIntentCache.remove(key)
            Log.d(TAG, "removed key=$key reason=$reasonName: no live history row")
            return
        }
        val row = notificationDao.getById(id)
        val now = System.currentTimeMillis()
        when (MirrorLifecycle.sourceRemoval(reasonName, row?.mirrorState)) {
            MirrorLifecycle.SourceRemoval.KEEP_AS_MIRROR -> {
                // Doorman swapped it for a mirror; keep its intents so Now's open and restore still work.
                Log.d(MIRROR_TAG, "original key=$key id=$id cancelled for mirror ${row?.mirrorId}; row stays live")
            }
            MirrorLifecycle.SourceRemoval.RECORD_BLOCKED -> {
                pendingIntentCache.remove(key)
                notificationDao.markRemovedByDoorman(id, reasonName, now)
                Log.d(MIRROR_TAG, "original key=$key id=$id blocked: recorded, not a dismissal")
            }
            MirrorLifecycle.SourceRemoval.RECORD_REMOVED -> {
                pendingIntentCache.remove(key)
                notificationDao.markRemoved(id, reasonName, now)
                // The original went some other way (race with our cancel): its mirror goes too.
                val mirrorId = row?.mirrorId
                if (mirrorId != null && row?.mirrorState in MirrorLifecycle.SHOWN_STATES) {
                    mirrorPoster.cancel(mirrorId)
                    notificationDao.setMirror(id, mirrorId, MirrorState.NONE.name, null)
                    Log.i(MIRROR_TAG, "original key=$key removed ($reasonName); cancelled its mirror id=$mirrorId")
                }
                Log.d(TAG, "removed key=$key id=$id updateCount=${row?.updateCount ?: 0} reason=$reasonName")
            }
        }
    }

    /**
     * A Doorman mirror left the shade. User removals (swipe, clear all, tap) are recorded on
     * the source row as that row's dismissal/open; Doorman's own cancels are already tracked.
     */
    private suspend fun handleMirrorRemoved(sbn: StatusBarNotification, reasonName: String) {
        if (!MirrorLifecycle.isUserMirrorRemoval(sbn.id, reasonName)) {
            Log.d(MIRROR_TAG, "mirror id=${sbn.id} removed by Doorman ($reasonName)")
            return
        }
        val rowId = sbn.notification?.extras?.getLong(MirrorMapping.EXTRA_SOURCE_ROW_ID, 0L)?.takeIf { it > 0 }
        val row = rowId?.let { notificationDao.getById(it) }?.takeIf { it.mirrorId == sbn.id }
            ?: notificationDao.findByMirrorId(sbn.id)
        if (row == null) {
            Log.w(MIRROR_TAG, "mirror id=${sbn.id} removed ($reasonName): no source row")
            return
        }
        notificationDao.markRemoved(row.id, reasonName, System.currentTimeMillis())
        // Gone by the user's hand: nothing left to decay.
        notificationDao.setMirror(row.id, sbn.id, row.mirrorState ?: MirrorState.MIRRORED.name, null)
        row.key?.let(pendingIntentCache::remove)
        mirrorPoster.pruneEmptySummaries()
        Log.i(MIRROR_TAG, "mirror id=${sbn.id} removed by user ($reasonName): recorded on row=${row.id}")
    }

    /**
     * Brings the live table in line with what is actually posted and records any
     * non-ongoing notifications posted while the listener was unbound. Rules are not
     * applied here: reconnecting must not suddenly cancel notifications the user can see.
     */
    private suspend fun reconcile() {
        val active = try {
            activeNotifications.orEmpty()
        } catch (e: Exception) {
            Log.w(TAG, "reconcile: activeNotifications unavailable", e)
            return
        }
        val ranking = try { currentRanking } catch (e: Exception) { null }

        val liveKeys = mutableListOf<String>()
        var historyAdded = 0
        for (sbn in active) {
            val notification = sbn.notification ?: continue
            if (isLive(notification)) {
                liveKeys += sbn.key
                cacheIntents(sbn.key, notification)
                liveNotificationDao.upsert(buildLive(sbn, notification))
            } else if (notificationDao.findIdByKey(sbn.key) == null) {
                handlePosted(sbn, ranking, applyRules = false)
                historyAdded++
            } else {
                // Already recorded; only refresh the process-scoped intents.
                cacheIntents(sbn.key, notification)
            }
        }
        val liveRemoved = if (liveKeys.isEmpty()) {
            liveNotificationDao.getAllKeys().size.also { liveNotificationDao.clear() }
        } else {
            liveNotificationDao.deleteNotIn(liveKeys)
        }
        Log.i(
            TAG,
            "reconcile: active=${active.size} live=${liveKeys.size} liveRemoved=$liveRemoved historyAdded=$historyAdded",
        )
    }

    /** Applies the first matching DISMISS_NOTIFICATION rule; true when the notification was auto-dismissed. */
    private suspend fun applyDismissRules(sbn: StatusBarNotification, entity: NotificationEntity, recordId: Long): Boolean {
        val evalContext = EvaluationContext(
            packageName = sbn.packageName,
            notificationTitle = entity.title,
            notificationText = entity.text,
            notificationPriority = entity.priority,
        )
        val dismissRule = ruleEngine.findMatchingRules(RulePillar.NOTIFICATION, evalContext)
            .firstOrNull { rule -> rule.actions.any { it.type == ActionType.DISMISS_NOTIFICATION } }
            ?: return false

        notificationDao.markAutoDismissed(
            id = recordId,
            ruleId = dismissRule.id,
            timestamp = System.currentTimeMillis(),
        )
        Log.d(TAG, "auto-dismiss key=${sbn.key} id=$recordId rule=${dismissRule.id}")
        cancelNotification(sbn.key)
        return true
    }

    // -- builders --

    private fun isLive(notification: Notification): Boolean {
        val extras = notification.extras
        return CaptureMapping.isLive(
            flags = notification.flags,
            template = extras?.getString(Notification.EXTRA_TEMPLATE),
            hasMediaSession = extras?.containsKey(Notification.EXTRA_MEDIA_SESSION) == true,
        )
    }

    private fun cacheIntents(key: String, notification: Notification) {
        pendingIntentCache.put(
            key = key,
            contentIntent = notification.contentIntent,
            actionIntents = notification.actions.orEmpty().map { it?.actionIntent },
        )
    }

    private fun buildLive(sbn: StatusBarNotification, notification: Notification): LiveNotificationEntity {
        val extras = notification.extras
        return LiveNotificationEntity(
            key = sbn.key,
            packageName = sbn.packageName,
            title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            category = notification.category,
            channelId = notification.channelId,
            isOngoing = sbn.isOngoing,
            postTime = sbn.postTime,
            smallIconPath = iconStore.save(sbn.packageName, notification.smallIcon),
            flags = notification.flags,
        )
    }

    private fun buildEntity(
        sbn: StatusBarNotification,
        notification: Notification,
        rankingMap: RankingMap?,
    ): Pair<NotificationEntity, LaneInput> {
        val extras = notification.extras
        val ranking = rankingMap?.let { map -> Ranking().takeIf { map.getRanking(sbn.key, it) } }

        val channelId = ranking?.channel?.id ?: notification.channelId
        val importance = ranking?.importance ?: 0
        val isConversation = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && ranking?.isConversation == true
        val shortcutId = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ranking?.conversationShortcutInfo?.id
        } else null) ?: notification.shortcutId

        val title = (extras?.getCharSequence(Notification.EXTRA_TITLE)
            ?: extras?.getCharSequence(Notification.EXTRA_TITLE_BIG))?.toString()
        val text = (extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras?.getCharSequence(Notification.EXTRA_TEXT))?.toString()
        val actions = notification.actions.orEmpty().filterNotNull()
        val hasRemoteInput = actions.any { !it.remoteInputs.isNullOrEmpty() }

        val laneInput = LaneInput(
            category = notification.category,
            channelId = channelId,
            importance = importance,
            isConversation = isConversation,
            isOngoing = sbn.isOngoing,
            hasRemoteInputAction = hasRemoteInput,
        )
        val lane = ProvisionalLaneClassifier.classify(laneInput)

        return NotificationEntity(
            packageName = sbn.packageName,
            appName = AppNameResolver.getAppName(applicationContext, sbn.packageName),
            title = title,
            text = text,
            subText = extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString(),
            category = notification.category,
            priority = @Suppress("DEPRECATION") notification.priority,
            timestamp = sbn.postTime,
            groupKey = sbn.groupKey,
            isOngoing = sbn.isOngoing,
            userAction = NotificationAction.NONE.name,
            actionTimestamp = null,
            ruleIdIfAutoDismissed = null,
            key = sbn.key,
            notifId = sbn.id,
            tag = sbn.tag,
            channelId = channelId,
            importance = importance,
            isConversation = isConversation,
            shortcutId = shortcutId,
            whenMs = notification.`when`,
            isGroupSummary = (notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0,
            flags = notification.flags,
            color = notification.color,
            smallIconPath = iconStore.save(sbn.packageName, notification.smallIcon),
            largeIconPath = iconStore.save(sbn.packageName, notification.getLargeIcon()),
            provisionalLane = lane.name,
            messagesJson = messagesJson(notification),
            actionsJson = actionsJson(actions),
        ) to laneInput
    }

    private fun messagesJson(notification: Notification): String? = try {
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        val messages = style?.messages.orEmpty()
        if (messages.isEmpty()) null else JSONArray().apply {
            messages.forEach { m ->
                put(
                    JSONObject()
                        .put("sender", m.person?.name?.toString())
                        .put("text", m.text?.toString())
                        .put("time", m.timestamp),
                )
            }
        }.toString()
    } catch (e: Exception) {
        Log.w(TAG, "messagesJson: failed to extract messages", e)
        null
    }

    private fun actionsJson(actions: List<Notification.Action>): String? {
        if (actions.isEmpty()) return null
        return JSONArray().apply {
            actions.forEach { a ->
                put(
                    JSONObject()
                        .put("title", a.title?.toString())
                        .put("hasRemoteInput", !a.remoteInputs.isNullOrEmpty())
                        .put("semanticAction", a.semanticAction),
                )
            }
        }.toString()
    }

    companion object {
        private const val TAG = "NotificationCapture"
        private const val LANES_TAG = "Lanes"
        private const val MIRROR_TAG = "Mirror"
        private const val BATCH_TAG = "Batch"

        /** The bound listener, or null while unbound; used by [NotificationActionsImpl]. */
        @Volatile
        internal var instance: NotificationCaptureService? = null
            private set
    }
}
