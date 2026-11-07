package com.usagecontrol.service.notification

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import com.usagecontrol.core.database.LaneRepository
import com.usagecontrol.core.database.dao.NotificationDao
import com.usagecontrol.core.rules.BatchSchedulePolicy
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One AlarmManager alarm per Batched lane, firing [BatchAlarmReceiver] when the lane's
 * held notifications are due (or when a due batch hits its max-delay bound). Exact while
 * idle when exact alarms are allowed, else a short inexact window. Alarms do not survive
 * reboot, force-stop or a clock change, so [rescheduleAll] rebuilds them from the
 * notifications table. Logged under the "Batch" tag.
 */
@Singleton
class BatchScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val notificationDao: NotificationDao,
    private val laneRepository: LaneRepository,
) {
    private val alarmManager: AlarmManager?
        get() = context.getSystemService(AlarmManager::class.java)

    /** Arms (or moves) [laneId]'s alarm to [atMillis], replacing any earlier one. */
    fun schedule(laneId: Long, atMillis: Long, reason: String) {
        val am = alarmManager ?: run {
            Log.w(TAG, "schedule lane=$laneId skipped: no AlarmManager")
            return
        }
        val pi = alarmIntent(laneId)
        val exact = canScheduleExact(am)
        try {
            if (exact) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi)
            } else {
                am.setWindow(AlarmManager.RTC_WAKEUP, atMillis, INEXACT_WINDOW_MS, pi)
            }
        } catch (e: SecurityException) {
            // Exact-alarm access revoked between the check and the call.
            Log.w(TAG, "exact alarm denied lane=$laneId; falling back to window", e)
            am.setWindow(AlarmManager.RTC_WAKEUP, atMillis, INEXACT_WINDOW_MS, pi)
        }
        Log.i(TAG, "alarm scheduled lane=$laneId at=$atMillis exact=$exact reason=$reason")
    }

    fun cancel(laneId: Long, reason: String) {
        alarmManager?.cancel(alarmIntent(laneId))
        Log.i(TAG, "alarm cancelled lane=$laneId reason=$reason")
    }

    /** Arms [laneId]'s alarm for its earliest held row; cancels it when nothing is held. */
    suspend fun ensureScheduled(laneId: Long, reason: String, now: Long = System.currentTimeMillis()) {
        val row = notificationDao.heldCountByLane().firstOrNull { it.laneId == laneId }
        val at = BatchSummaryMapping.alarmAt(row?.nextHeldUntil, now)
        if (row == null || row.count == 0 || at == null) {
            cancel(laneId, "$reason:none-held")
        } else {
            schedule(laneId, at, reason)
        }
    }

    /**
     * Re-arms every lane with held rows. With [recomputeTimes] (clock or time-zone change,
     * boot), rows not yet due are re-pointed at the lane's next batch in the current zone,
     * since a stored 12:30 instant means 12:30 only in the zone it was computed in.
     * Returns the number of lanes armed.
     */
    suspend fun rescheduleAll(reason: String, recomputeTimes: Boolean, now: Long = System.currentTimeMillis()): Int {
        val rows = notificationDao.heldCountByLane()
        var armed = 0
        for (row in rows) {
            var next = row.nextHeldUntil ?: now
            if (recomputeTimes && next > now) {
                val lane = laneRepository.getLane(row.laneId)
                val times = BatchSchedulePolicy.parseBatchTimes(lane?.batchTimesJson)
                val recomputed = BatchSchedulePolicy.nextBatchAtMillis(times, now, ZoneId.systemDefault())
                if (recomputed != next) {
                    notificationDao.rescheduleHeld(row.laneId, recomputed)
                    Log.i(TAG, "held lane=${row.laneId} re-pointed $next -> $recomputed ($reason)")
                    next = recomputed
                }
            }
            val at = BatchSummaryMapping.alarmAt(next, now) ?: continue
            schedule(row.laneId, at, reason)
            armed++
        }
        Log.i(TAG, "rescheduleAll reason=$reason lanes=$armed held=${rows.sumOf { it.count }}")
        return armed
    }

    private fun canScheduleExact(am: AlarmManager): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()

    private fun alarmIntent(laneId: Long): PendingIntent {
        val intent = Intent(context, BatchAlarmReceiver::class.java)
            .setAction(BatchAlarmReceiver.ACTION_FIRE)
            // Distinct data per lane so filterEquals never collapses two lanes' alarms.
            .setData(Uri.parse(BatchSummaryMapping.deepLinkFor(laneId)))
            .putExtra(BatchAlarmReceiver.EXTRA_LANE_ID, laneId)
        return PendingIntent.getBroadcast(
            context,
            BatchSummaryMapping.alarmRequestCode(laneId),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface SchedulerEntryPoint {
        fun batchScheduler(): BatchScheduler
        fun mirrorSnoozer(): MirrorSnoozer
    }

    companion object {
        private const val TAG = "Batch"

        /** Inexact fallback: deliver within 10 minutes of the batch time. */
        private const val INEXACT_WINDOW_MS = 10 * 60_000L

        private val broadcastScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /**
         * Runs [rescheduleAll] (and the mirror snooze re-arm) from a manifest receiver (boot, clock change, exact-alarm
         * permission change, app update), keeping the broadcast alive until it finishes.
         */
        fun rescheduleFromBroadcast(receiver: BroadcastReceiver, context: Context, reason: String, recomputeTimes: Boolean) {
            val deps = EntryPointAccessors.fromApplication(context.applicationContext, SchedulerEntryPoint::class.java)
            val scheduler = deps.batchScheduler()
            val snoozer = deps.mirrorSnoozer()
            val pending = receiver.goAsync()
            broadcastScope.launch {
                try {
                    scheduler.rescheduleAll(reason, recomputeTimes)
                } catch (e: Exception) {
                    Log.e(TAG, "rescheduleAll failed reason=$reason", e)
                }
                try {
                    // Mirror snoozes (R015) share the lifecycle; their ends are absolute, so only re-arm.
                    snoozer.rescheduleAll(reason)
                } catch (e: Exception) {
                    Log.e(TAG, "snooze rescheduleAll failed reason=$reason", e)
                } finally {
                    pending.finish()
                }
            }
        }
    }
}

/** Re-arms batch and mirror snooze alarms after a clock/time-zone change, exact-alarm permission change or app update. */
class BatchRescheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val recompute = action == Intent.ACTION_TIME_CHANGED || action == Intent.ACTION_TIMEZONE_CHANGED
        if (action !in HANDLED) return
        BatchScheduler.rescheduleFromBroadcast(this, context, action.substringAfterLast('.'), recompute)
    }

    private companion object {
        val HANDLED = setOf(
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
        )
    }
}
