package com.usagecontrol.service.notification

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * A Batched lane's alarm fired (armed by [BatchScheduler]): [BatchDelivery.onAlarm] posts
 * the batch summary, defers it to a breakpoint within the max-delay bound, or re-arms.
 * Dependencies come from a Hilt entry point so the receiver needs no Hilt_ superclass.
 */
class BatchAlarmReceiver : BroadcastReceiver() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface ReceiverEntryPoint {
        fun batchDelivery(): BatchDelivery
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_FIRE) return
        val laneId = intent.getLongExtra(EXTRA_LANE_ID, -1L).takeIf { it > 0 }
            ?: BatchSummaryMapping.laneIdFromDeepLink(intent.dataString)
        if (laneId == null) {
            Log.w(TAG, "alarm ignored: no lane id in ${intent.dataString}")
            return
        }
        val delivery = EntryPointAccessors
            .fromApplication(context.applicationContext, ReceiverEntryPoint::class.java)
            .batchDelivery()
        val pending = goAsync()
        scope.launch {
            try {
                delivery.onAlarm(laneId)
            } catch (e: Exception) {
                Log.e(TAG, "alarm handling failed lane=$laneId", e)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val TAG = "Batch"
        const val ACTION_FIRE = "com.usagecontrol.action.BATCH_ALARM"
        const val EXTRA_LANE_ID = "laneId"

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
