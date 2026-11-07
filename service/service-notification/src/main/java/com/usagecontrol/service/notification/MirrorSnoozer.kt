package com.usagecontrol.service.notification

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.usagecontrol.core.common.MirrorActions.SnoozeResult
import com.usagecontrol.core.database.LaneRepository
import com.usagecontrol.core.database.dao.NotificationDao
import com.usagecontrol.core.rules.MirrorPolicy
import com.usagecontrol.core.rules.SnoozePolicy
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Snooze until a time for Doorman mirrors (R015). A snoozed row is SNOOZED with its end in
 * heldUntil (the S03 hold column); one AlarmManager alarm is armed for the earliest snooze
 * end and, when it fires, every due row is re-posted as a mirror. The alarm does not survive
 * reboot or a clock change, so [rescheduleAll] re-arms it from the table (BootReceiver,
 * BatchRescheduleReceiver). Snooze ends are absolute instants, so nothing is recomputed.
 * Logged under the "Snooze" tag.
 */
@Singleton
class MirrorSnoozer @Inject constructor(
    @ApplicationContext private val context: Context,
    private val notificationDao: NotificationDao,
    private val laneRepository: LaneRepository,
    private val mirrorPoster: MirrorPoster,
) {
    private val mutex = Mutex()

    private val alarmManager: AlarmManager?
        get() = context.getSystemService(AlarmManager::class.java)

    suspend fun snooze(rowId: Long, untilMillis: Long, now: Long = System.currentTimeMillis()): SnoozeResult = locked {
        val row = notificationDao.getById(rowId)
            ?: return@locked SnoozeResult.NOT_FOUND.also { Log.w(TAG, "snooze row=$rowId: not found") }
        if (!SnoozePolicy.isValid(untilMillis, now)) {
            Log.w(TAG, "snooze row=$rowId: invalid until=$untilMillis now=$now")
            return@locked SnoozeResult.INVALID_TIME
        }
        if (!SnoozeMapping.canSnooze(row.mirrorState)) {
            Log.w(TAG, "snooze row=$rowId: not mirrored (state=${row.mirrorState})")
            return@locked SnoozeResult.NOT_MIRRORED
        }
        // Persist first: the mirror's removal callback then sees a Doorman cancel of a SNOOZED row.
        val updated = notificationDao.setSnoozed(rowId, untilMillis)
        if (updated == 0) return@locked SnoozeResult.FAILED
        row.mirrorId?.let(mirrorPoster::cancel)
        mirrorPoster.pruneEmptySummaries()
        Log.i(TAG, "snoozed row=$rowId mirror=${row.mirrorId} until=$untilMillis inMs=${untilMillis - now}")
        armLocked("snooze", now)
        SnoozeResult.SNOOZED
    }

    /** The snooze alarm fired: re-post every due row as a mirror, then re-arm for the next. */
    suspend fun onAlarm(now: Long = System.currentTimeMillis()) = locked {
        val due = notificationDao.dueSnoozed(now)
        Log.i(TAG, "alarm fire due=${due.size}")
        if (due.isNotEmpty()) {
            val lanes = laneRepository.getLanes()
            for (row in due) {
                val lane = MirrorLifecycle.restoreLane(row.laneId, lanes)
                if (lane == null) {
                    Log.w(TAG, "unsnooze row=${row.id}: no mirrorable lane; retrying later")
                    continue
                }
                val mirrorId = mirrorPoster.post(row, lane, original = null, silent = false)
                if (mirrorId == null) {
                    Log.w(TAG, "unsnooze row=${row.id}: post failed; retrying later")
                    continue
                }
                val decayAt = MirrorPolicy.decayAt(now, lane.decayMinutes)
                notificationDao.markUnsnoozed(row.id, mirrorId, decayAt)
                Log.i(TAG, "re-posted row=${row.id} mirror=$mirrorId lane=${lane.id} decayAt=$decayAt")
                if (decayAt != null) {
                    try {
                        MirrorDecayWorker.scheduleNext(context, notificationDao.nextDecayAt(), now)
                    } catch (e: IllegalStateException) {
                        Log.w(TAG, "decay scheduling failed; periodic pass will catch up", e)
                    }
                }
            }
        }
        armLocked("after-fire", now, retryFailed = true)
    }

    /** Re-arms the snooze alarm from the table (boot, clock change, app update). */
    suspend fun rescheduleAll(reason: String, now: Long = System.currentTimeMillis()) = locked {
        armLocked(reason, now)
    }

    private suspend fun armLocked(reason: String, now: Long, retryFailed: Boolean = false) {
        val next = notificationDao.nextSnoozedUntil()
        val at = SnoozeMapping.alarmAt(next, now, retryFailed)
        if (at == null) {
            alarmManager?.cancel(alarmIntent())
            Log.i(TAG, "alarm cancelled reason=$reason: nothing snoozed")
            return
        }
        val am = alarmManager ?: return
        val pi = alarmIntent()
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        try {
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else am.setWindow(AlarmManager.RTC_WAKEUP, at, INEXACT_WINDOW_MS, pi)
        } catch (e: SecurityException) {
            Log.w(TAG, "exact alarm denied; falling back to window", e)
            am.setWindow(AlarmManager.RTC_WAKEUP, at, INEXACT_WINDOW_MS, pi)
        }
        Log.i(TAG, "alarm scheduled at=$at exact=$exact reason=$reason snoozed=${notificationDao.snoozedCount()}")
    }

    private fun alarmIntent(): PendingIntent = PendingIntent.getBroadcast(
        context,
        SnoozeMapping.ALARM_REQUEST_CODE,
        Intent(context, SnoozeAlarmReceiver::class.java).setAction(SnoozeAlarmReceiver.ACTION_FIRE),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private suspend fun <T> locked(block: suspend () -> T): T = withContext(Dispatchers.IO) { mutex.withLock { block() } }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface SnoozerEntryPoint {
        fun mirrorSnoozer(): MirrorSnoozer
    }

    companion object {
        private const val TAG = "Snooze"
        private const val INEXACT_WINDOW_MS = 60_000L

        private val broadcastScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /** Runs [block] on the snoozer from a manifest receiver, keeping the broadcast alive until it finishes. */
        fun fromBroadcast(receiver: BroadcastReceiver, context: Context, what: String, block: suspend MirrorSnoozer.() -> Unit) {
            val snoozer = EntryPointAccessors
                .fromApplication(context.applicationContext, SnoozerEntryPoint::class.java)
                .mirrorSnoozer()
            val pending = receiver.goAsync()
            broadcastScope.launch {
                try {
                    snoozer.block()
                } catch (e: Exception) {
                    Log.e(TAG, "$what failed", e)
                } finally {
                    pending.finish()
                }
            }
        }
    }
}

/** The mirror snooze alarm fired (armed by [MirrorSnoozer]). */
class SnoozeAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_FIRE) return
        MirrorSnoozer.fromBroadcast(this, context, "snooze alarm") { onAlarm() }
    }

    companion object {
        const val ACTION_FIRE = "com.usagecontrol.action.SNOOZE_ALARM"
    }
}

/** Pure snooze rules for [MirrorSnoozer] and [MirrorPoster]; JVM-testable without a device. */
object SnoozeMapping {

    const val SNOOZED_STATE = "SNOOZED"

    /** Disjoint from batch request codes (laneId * 8 + 0..7, always >= 8 for real lanes). */
    const val ALARM_REQUEST_CODE = 5

    /** A row whose re-post failed is retried this long after the alarm fired. */
    const val RETRY_MS = 5 * 60_000L

    /** Only a shown mirror can be snoozed. */
    fun canSnooze(mirrorState: String?): Boolean = mirrorState in MirrorLifecycle.SHOWN_STATES

    /**
     * When to arm the alarm for the earliest snooze end [next]. Rows still due right after a
     * fire ([retryFailed]) failed to re-post, so wait [RETRY_MS] rather than spin.
     */
    fun alarmAt(next: Long?, now: Long, retryFailed: Boolean = false): Long? {
        val at = SnoozePolicy.alarmAt(next, now) ?: return null
        return if (retryFailed && at <= now) now + RETRY_MS else at
    }

    /** Request code for a mirror's Snooze action, distinct per mirror. */
    fun actionRequestCode(mirrorId: Int): Int = mirrorId xor 0x0050_0000
}
