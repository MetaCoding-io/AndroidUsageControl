package com.usagecontrol.feature.settings

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException

/**
 * WorkManager worker that runs daily to clean up old data (rows, stored icons and cached
 * PendingIntents) based on the configured retention period. See [RetentionCleaner].
 */
@HiltWorker
class CleanupWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val retentionCleaner: RetentionCleaner,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("usage_control_settings", Context.MODE_PRIVATE)
        val retentionDays = prefs.getInt("retention_days", 30)
        return try {
            retentionCleaner.run(retentionDays)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(RetentionCleaner.TAG, "cleanup failed; will retry", e)
            Result.retry()
        }
    }

    companion object {
        const val WORK_NAME = "data_cleanup"
    }
}
