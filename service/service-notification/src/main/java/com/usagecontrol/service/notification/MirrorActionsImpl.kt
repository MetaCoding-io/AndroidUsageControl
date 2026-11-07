package com.usagecontrol.service.notification

import android.content.Context
import android.util.Log
import com.usagecontrol.core.common.MirrorActions
import com.usagecontrol.core.common.MirrorActions.RestoreResult
import com.usagecontrol.core.database.LaneRepository
import com.usagecontrol.core.database.dao.NotificationDao
import com.usagecontrol.core.database.entity.MirrorState
import com.usagecontrol.core.model.LanePolicy
import com.usagecontrol.core.model.NotificationAction
import com.usagecontrol.core.rules.MirrorPolicy
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** [MirrorActions] backed by [MirrorPoster]; every restore is logged under the "Mirror" tag. */
@Singleton
class MirrorActionsImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val notificationDao: NotificationDao,
    private val laneRepository: LaneRepository,
    private val mirrorPoster: MirrorPoster,
    private val batchDelivery: BatchDelivery,
    private val batchScheduler: BatchScheduler,
    private val mirrorSnoozer: MirrorSnoozer,
) : MirrorActions {

    override suspend fun restore(recordId: Long): RestoreResult = withContext(Dispatchers.IO) {
        val row = notificationDao.getById(recordId)
            ?: return@withContext RestoreResult.NOT_FOUND.also { Log.w(TAG, "restore row=$recordId: not found") }
        val lane = MirrorLifecycle.restoreLane(row.laneId, laneRepository.getLanes())
            ?: return@withContext RestoreResult.NO_LANE.also { Log.w(TAG, "restore row=$recordId: no mirrorable lane") }
        // No live original: the mirror is rebuilt from stored fields and opens the cached intent or the app.
        val mirrorId = mirrorPoster.post(row, lane, original = null, silent = true)
            ?: return@withContext RestoreResult.FAILED.also { Log.w(TAG, "restore row=$recordId: post failed") }
        val now = System.currentTimeMillis()
        val decayAt = MirrorPolicy.decayAt(now, lane.decayMinutes)
        notificationDao.setMirror(row.id, mirrorId, MirrorState.RESTORED.name, decayAt)
        // Un-archive so the row shows in Now again alongside its mirror.
        if (row.userAction == NotificationAction.ARCHIVED.name) notificationDao.clearUserAction(row.id)
        if (decayAt != null) {
            try {
                MirrorDecayWorker.scheduleNext(context, notificationDao.nextDecayAt(), now)
            } catch (e: IllegalStateException) {
                Log.w(TAG, "restore row=$recordId: decay scheduling failed", e)
            }
        }
        Log.i(TAG, "restore row=$recordId mirror=$mirrorId lane=${lane.id} decayAt=$decayAt")
        RestoreResult.RESTORED
    }

    override suspend fun deliverHeld(laneId: Long): Int {
        val delivered = batchDelivery.deliverAll(laneId, reason = "deliver-now")
        Log.i(BATCH_TAG, "action deliver-now lane=$laneId delivered=$delivered (from Now)")
        return delivered
    }

    override suspend fun onLaneScheduleChanged(laneId: Long) {
        val lane = laneRepository.getLane(laneId)
        if (lane != null && lane.policy != LanePolicy.Batched) {
            // Nothing should wait for a batch that no longer exists.
            val delivered = batchDelivery.deliverAll(laneId, reason = "lane-not-batched")
            Log.i(BATCH_TAG, "lane edited lane=$laneId policy=${lane.policy}: delivered held=$delivered")
            return
        }
        val armed = batchScheduler.rescheduleAll("lane-edited:$laneId", recomputeTimes = true)
        Log.i(BATCH_TAG, "lane edited lane=$laneId times=${lane?.batchTimesJson}: lanes armed=$armed")
    }

    override suspend fun snooze(recordId: Long, untilMillis: Long): MirrorActions.SnoozeResult =
        mirrorSnoozer.snooze(recordId, untilMillis)

    private companion object {
        const val TAG = "Mirror"
        const val BATCH_TAG = "Batch"
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class MirrorActionsModule {
    @Binds
    abstract fun bindMirrorActions(impl: MirrorActionsImpl): MirrorActions
}
