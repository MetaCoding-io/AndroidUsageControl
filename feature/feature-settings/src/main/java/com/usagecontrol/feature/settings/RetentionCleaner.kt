package com.usagecontrol.feature.settings

import android.util.Log
import com.usagecontrol.core.common.TimeUtils
import com.usagecontrol.core.database.dao.ContextSnapshotDao
import com.usagecontrol.core.database.dao.NotificationDao
import com.usagecontrol.core.database.dao.SuggestionDao
import com.usagecontrol.core.database.dao.UsageDao
import com.usagecontrol.service.notification.IconStore
import com.usagecontrol.service.notification.PendingIntentCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Retention pass (R007) shared by [CleanupWorker] and Settings' "Run Cleanup Now": deletes rows
 * older than the retention window, then the files and caches they owned (stored icons and
 * cached PendingIntents for their keys). Logged under tag Cleanup.
 */
class RetentionCleaner @Inject constructor(
    private val notificationDao: NotificationDao,
    private val usageDao: UsageDao,
    private val contextSnapshotDao: ContextSnapshotDao,
    private val suggestionDao: SuggestionDao,
    private val iconStore: IconStore,
    private val pendingIntentCache: PendingIntentCache,
) {

    data class Result(
        val notifications: Int,
        val usage: Int,
        val snapshots: Int,
        val suggestions: Int,
        val icons: Int,
        val intents: Int,
    )

    suspend fun run(retentionDays: Int): Result {
        val cutoff = TimeUtils.daysAgo(retentionDays)
        val cutoffDate = TimeUtils.formatDate(cutoff)

        // Keys are unique per row, so a deleted row's key is owned by no surviving row.
        val deletedKeys = notificationDao.keysOlderThan(cutoff)
        val notifications = notificationDao.deleteOlderThan(cutoff)
        val usage = usageDao.deleteOlderThan(cutoffDate)
        val snapshots = contextSnapshotDao.deleteOlderThan(cutoff)
        val suggestions = suggestionDao.deleteResolved(cutoff)
        val intents = pendingIntentCache.removeAll(deletedKeys)
        val referencedIcons = notificationDao.getAllIconPaths().toSet()
        val icons = withContext(Dispatchers.IO) { iconStore.pruneUnreferenced(referencedIcons) }

        val result = Result(notifications, usage, snapshots, suggestions, icons, intents)
        Log.i(
            TAG,
            "pruned retentionDays=$retentionDays rows=$notifications usage=$usage snapshots=$snapshots " +
                "suggestions=$suggestions icons=$icons parcels=$intents (keys=${deletedKeys.size})",
        )
        return result
    }

    companion object {
        const val TAG = "Cleanup"
    }
}
