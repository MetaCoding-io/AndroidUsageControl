package com.usagecontrol.service.notification

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import com.usagecontrol.core.database.LaneRepository
import com.usagecontrol.core.database.dao.NotificationDao
import com.usagecontrol.core.database.entity.NotificationEntity
import com.usagecontrol.core.model.Lane
import com.usagecontrol.core.model.LanePolicy
import com.usagecontrol.core.rules.BatchSchedulePolicy
import com.usagecontrol.core.rules.BreakpointEvent
import com.usagecontrol.core.rules.MirrorPolicy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Delivers Batched-lane holds (S03): posts the lane's batch summary when its alarm fires
 * or a breakpoint arrives after the batch time, and carries out the summary's Deliver all
 * (held rows become mirrors) and Keep holding (held rows move to the next batch) actions.
 * Every step is logged under the "Batch" tag; calls are serialised by a mutex.
 */
@Singleton
class BatchDelivery @Inject constructor(
    @ApplicationContext private val context: Context,
    private val notificationDao: NotificationDao,
    private val laneRepository: LaneRepository,
    private val mirrorPoster: MirrorPoster,
    private val batchScheduler: BatchScheduler,
) {
    private val mutex = Mutex()

    private val manager: NotificationManager?
        get() = context.getSystemService(NotificationManager::class.java)

    /** [laneId]'s alarm fired: post the summary, defer it to a breakpoint, or re-arm. */
    suspend fun onAlarm(laneId: Long, now: Long = System.currentTimeMillis()) = locked {
        val held = notificationDao.heldForLane(laneId)
        Log.i(TAG, "alarm fire lane=$laneId held=${held.size}")
        if (held.isEmpty()) {
            cancelSummary(laneId)
            return@locked
        }
        val lane = laneRepository.getLane(laneId)
        if (lane == null || lane.policy != LanePolicy.Batched) {
            // The lane was deleted or stopped batching: nothing should stay held behind it.
            deliverLocked(laneId, held, "lane-not-batched", now)
            return@locked
        }
        val dueAt = held.mapNotNull { it.heldUntil }.minOrNull() ?: now
        when (val outcome = BatchSummaryMapping.tickOutcome(dueAt, now, isScreenInteractive())) {
            is TickOutcome.Deliver -> postSummaryLocked(lane, held, outcome.reason, now)
            is TickOutcome.Defer -> {
                Log.i(TAG, "deferral lane=$laneId reason=${outcome.reason} until=${outcome.untilMillis} (max-delay)")
                batchScheduler.schedule(laneId, outcome.untilMillis, "max-delay")
            }
            is TickOutcome.NotDue -> batchScheduler.schedule(laneId, outcome.atMillis, "not-due")
        }
    }

    /** A breakpoint (screen off): post summaries for every lane whose batch is already due. */
    suspend fun onBreakpoint(event: BreakpointEvent, now: Long = System.currentTimeMillis()) = locked {
        val due = notificationDao.heldCountByLane().filter { (it.nextHeldUntil ?: Long.MAX_VALUE) <= now }
        if (due.isEmpty()) return@locked
        for (row in due) {
            val decision = BatchSchedulePolicy.deliverEarlyAt(event, row.nextHeldUntil ?: now, now)
            Log.i(TAG, "breakpoint $event lane=${row.laneId} deliver=${decision.deliver} reason=${decision.reason}")
            if (!decision.deliver) continue
            val lane = laneRepository.getLane(row.laneId)
            val held = notificationDao.heldForLane(row.laneId)
            if (lane == null || lane.policy != LanePolicy.Batched) {
                deliverLocked(row.laneId, held, "lane-not-batched", now)
            } else {
                postSummaryLocked(lane, held, decision.reason, now)
            }
        }
    }

    /**
     * Deliver all: mirrors up to [MAX_DELIVER_PER_PASS] held rows of [laneId] and marks them
     * DELIVERED. Rows whose mirror cannot be posted stay HELD. Returns the number delivered.
     */
    suspend fun deliverAll(laneId: Long, reason: String = "deliver-all", now: Long = System.currentTimeMillis()): Int =
        locked { deliverLocked(laneId, notificationDao.heldForLane(laneId), reason, now) }

    /** Keep holding: moves [laneId]'s held rows to its next batch time and clears the summary. */
    suspend fun keepHolding(laneId: Long, now: Long = System.currentTimeMillis()) = locked {
        val lane = laneRepository.getLane(laneId)
        val next = nextBatchFor(lane, now)
        val moved = notificationDao.rescheduleHeld(laneId, next)
        cancelSummary(laneId)
        if (moved > 0) batchScheduler.schedule(laneId, next, "keep-holding") else batchScheduler.cancel(laneId, "keep-holding:none-held")
        Log.i(TAG, "action keep-holding lane=$laneId moved=$moved nextBatch=$next")
    }

    // -- under the mutex --

    private suspend fun postSummaryLocked(lane: Lane, held: List<NotificationEntity>, reason: String, now: Long) {
        val summary = BatchSummaryMapping.build(lane.id, lane.name, held.map { HeldItem(it.appName, it.title, it.text) })
        if (summary == null) {
            cancelSummary(lane.id)
            return
        }
        if (!notifySummary(lane, summary)) {
            // Rows stay due: retry at the max-delay bound (a screen-off breakpoint may retry sooner).
            val retryAt = BatchSchedulePolicy.deferralDeadline(now, BatchSchedulePolicy.DEFAULT_MAX_DELAY_MINUTES)
            batchScheduler.schedule(lane.id, retryAt, "summary-retry")
            return
        }
        // Ignoring or swiping the summary keeps the rows held; they roll into the next batch.
        val next = nextBatchFor(lane, now)
        notificationDao.rescheduleHeld(lane.id, next)
        batchScheduler.schedule(lane.id, next, "next-batch")
        Log.i(TAG, "summary posted lane=${lane.id} count=${summary.count} reason=$reason nextBatch=$next")
    }

    private suspend fun deliverLocked(laneId: Long, held: List<NotificationEntity>, reason: String, now: Long): Int {
        if (held.isEmpty()) {
            cancelSummary(laneId)
            batchScheduler.cancel(laneId, "$reason:none-held")
            return 0
        }
        val lane = MirrorLifecycle.restoreLane(laneId, laneRepository.getLanes())
        if (lane == null) {
            Log.w(TAG, "deliver lane=$laneId reason=$reason: no mirrorable lane; ${held.size} stay held")
            return 0
        }
        val batch = held.take(MAX_DELIVER_PER_PASS)
        val posted = batch.mapNotNull { row ->
            mirrorPoster.post(row, lane, original = null, silent = true)?.let { row.id to it }
        }
        val decayAt = MirrorPolicy.decayAt(now, lane.decayMinutes)
        if (posted.isNotEmpty()) {
            notificationDao.markDelivered(posted.map { it.first }, now)
            posted.forEach { (rowId, mirrorId) -> notificationDao.setDeliveredMirror(rowId, mirrorId, decayAt) }
        }
        val failed = batch.size - posted.size
        val remaining = held.size - posted.size
        Log.i(TAG, "action $reason lane=$laneId delivered=${posted.size} failed=$failed remaining=$remaining")
        if (decayAt != null && posted.isNotEmpty()) scheduleDecay(now)

        if (remaining == 0) {
            cancelSummary(laneId)
            batchScheduler.cancel(laneId, "$reason:all-delivered")
        } else {
            val batchedLane = laneRepository.getLane(laneId)?.takeIf { it.policy == LanePolicy.Batched }
            val leftover = notificationDao.heldForLane(laneId)
            if (batchedLane != null && leftover.isNotEmpty()) {
                // Over the per-pass cap (or some posts failed): show what is still held.
                postSummaryLocked(batchedLane, leftover, "remaining-after-$reason", now)
            } else {
                cancelSummary(laneId)
            }
            batchScheduler.ensureScheduled(laneId, "$reason:remaining", now)
        }
        return posted.size
    }

    private fun nextBatchFor(lane: Lane?, now: Long): Long =
        BatchSchedulePolicy.nextBatchAtMillis(
            BatchSchedulePolicy.parseBatchTimes(lane?.batchTimesJson),
            now,
            ZoneId.systemDefault(),
        )

    private fun notifySummary(lane: Lane, summary: BatchSummary): Boolean {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            Log.w(TAG, "summary lane=${lane.id} skipped: notifications disabled for Doorman")
            return false
        }
        val nm = manager ?: return false
        val channelId = mirrorPoster.ensureBatchChannel(lane) ?: return false
        val style = Notification.InboxStyle()
        summary.lines.forEach(style::addLine)
        summary.summaryText?.let(style::setSummaryText)
        val builder = Notification.Builder(context, channelId)
            .setSmallIcon(Icon.createWithResource(context, SMALL_ICON))
            .setColor(lane.colorArgb)
            .setContentTitle(summary.title)
            .setContentText(summary.text)
            .setStyle(style)
            .setNumber(summary.count)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setShowWhen(true)
            .setAutoCancel(true)
            .setContentIntent(openIntent(summary))
        summary.actions.forEach { action ->
            val pi = if (action == BatchAction.OPEN) openIntent(summary) else BatchActionReceiver.pendingIntent(context, lane.id, action)
            builder.addAction(Notification.Action.Builder(null as Icon?, action.label, pi).build())
        }
        return try {
            nm.notify(BatchSummaryMapping.summaryIdFor(lane.id), builder.build())
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "summary post denied lane=${lane.id}", e)
            false
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "summary post rejected lane=${lane.id}", e)
            false
        }
    }

    private fun openIntent(summary: BatchSummary): PendingIntent {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(summary.deepLink))
            .setPackage(context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            context,
            BatchSummaryMapping.requestCode(summary.laneId, BatchAction.OPEN),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    fun cancelSummary(laneId: Long) {
        NotificationManagerCompat.from(context).cancel(BatchSummaryMapping.summaryIdFor(laneId))
    }

    private fun isScreenInteractive(): Boolean =
        context.getSystemService(PowerManager::class.java)?.isInteractive ?: true

    private suspend fun scheduleDecay(now: Long) {
        try {
            MirrorDecayWorker.scheduleNext(context, notificationDao.nextDecayAt(), now)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "decay scheduling failed; periodic pass will catch up", e)
        }
    }

    private suspend fun <T> locked(block: suspend () -> T): T = withContext(Dispatchers.IO) { mutex.withLock { block() } }

    companion object {
        private const val TAG = "Batch"

        /** Android keeps ~50 notifications per app; one pass never posts more mirrors than this. */
        const val MAX_DELIVER_PER_PASS = 40

        private val SMALL_ICON = android.R.drawable.ic_popup_reminder
    }
}
