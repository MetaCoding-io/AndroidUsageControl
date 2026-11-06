package com.usagecontrol.service.notification

import android.app.PendingIntent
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
 * Batch summary actions: Deliver all (held rows become mirrors) and Keep holding (held rows
 * move to the next batch). Open is an activity PendingIntent and never reaches here. Both
 * actions clear the summary. Explicit, immutable in-app PendingIntents only.
 */
class BatchActionReceiver : BroadcastReceiver() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface ReceiverEntryPoint {
        fun batchDelivery(): BatchDelivery
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = BatchAction.fromIntentAction(intent.action)
        val laneId = intent.getLongExtra(EXTRA_LANE_ID, -1L)
        if (action == null || action == BatchAction.OPEN || laneId <= 0) {
            Log.w(TAG, "batch action ignored: action=${intent.action} lane=$laneId")
            return
        }
        val delivery = EntryPointAccessors
            .fromApplication(context.applicationContext, ReceiverEntryPoint::class.java)
            .batchDelivery()
        val pending = goAsync()
        scope.launch {
            try {
                Log.i(TAG, "action taken ${action.name} lane=$laneId")
                when (action) {
                    BatchAction.DELIVER_ALL -> delivery.deliverAll(laneId)
                    BatchAction.KEEP_HOLDING -> delivery.keepHolding(laneId)
                    BatchAction.OPEN -> Unit
                }
            } catch (e: Exception) {
                Log.e(TAG, "batch action ${action.name} failed lane=$laneId", e)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val TAG = "Batch"
        const val EXTRA_LANE_ID = "laneId"

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun pendingIntent(context: Context, laneId: Long, action: BatchAction): PendingIntent {
            val intent = Intent(context, BatchActionReceiver::class.java)
                .setAction(action.intentAction)
                .putExtra(EXTRA_LANE_ID, laneId)
            return PendingIntent.getBroadcast(
                context,
                BatchSummaryMapping.requestCode(laneId, action),
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
    }
}
