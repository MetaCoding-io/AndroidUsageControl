package com.usagecontrol.service.notification

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.usagecontrol.core.database.dao.NotificationDao
import com.usagecontrol.core.database.entity.MirrorState
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit

/**
 * Cancels Doorman mirrors whose lane decay time has passed and marks their source rows
 * DECAYED (R014). Runs every 15 minutes as a safety net plus a one-off pass scheduled at
 * the earliest pending decayAt, so a mirror decays close to on time.
 */
@HiltWorker
class MirrorDecayWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val notificationDao: NotificationDao,
    private val mirrorPoster: MirrorPoster,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val now = System.currentTimeMillis()
        var decayed = 0
        do {
            val due = notificationDao.dueForDecay(now, BATCH)
            due.forEach { row ->
                row.mirrorId?.let(mirrorPoster::cancel)
                notificationDao.setMirrorState(row.id, MirrorState.DECAYED.name)
                notificationDao.markRemovedByDoorman(row.id, MirrorLifecycle.REASON_DECAYED, now)
                Log.i(TAG, "decayed mirror id=${row.mirrorId} row=${row.id} pkg=${row.packageName} decayAt=${row.decayAt}")
            }
            decayed += due.size
        } while (due.size == BATCH)
        if (decayed > 0) mirrorPoster.pruneEmptySummaries()
        val next = notificationDao.nextDecayAt()
        Log.i(TAG, "decay pass: decayed=$decayed next=$next")
        // REPLACE would cancel this very run when it is the one-off pass; chain after it instead.
        scheduleNext(applicationContext, next, now, ExistingWorkPolicy.APPEND_OR_REPLACE)
        return Result.success()
    }

    companion object {
        private const val TAG = "Mirror"
        private const val BATCH = 200
        const val PERIODIC_WORK_NAME = "mirror_decay_periodic"
        const val ONE_OFF_WORK_NAME = "mirror_decay_next"

        /** Enqueues the 15-minute safety-net pass; keeps an existing schedule. */
        fun schedulePeriodic(context: Context) {
            val request = PeriodicWorkRequestBuilder<MirrorDecayWorker>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(PERIODIC_WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        /**
         * Schedules the one-off pass to fire at [nextDecayAt] (the earliest pending decay),
         * replacing a pending later one by default. Does nothing when nothing is pending.
         */
        fun scheduleNext(
            context: Context,
            nextDecayAt: Long?,
            now: Long = System.currentTimeMillis(),
            policy: ExistingWorkPolicy = ExistingWorkPolicy.REPLACE,
        ) {
            val delay = MirrorLifecycle.decayDelayMs(nextDecayAt, now) ?: return
            val request = OneTimeWorkRequestBuilder<MirrorDecayWorker>()
                .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(ONE_OFF_WORK_NAME, policy, request)
            Log.d(TAG, "decay pass scheduled in ${delay}ms")
        }
    }
}
