package com.usagecontrol.service.notification

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.usagecontrol.core.common.ArchiveLink
import com.usagecontrol.core.database.LaneRepository
import com.usagecontrol.core.database.dao.NotificationDao
import com.usagecontrol.core.rules.DigestBuilder
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * Posts the on-device template daily digest (R016): one notification on Doorman's digest
 * channel summarising the last 24 hours (DigestBuilder), opening the Archive. Runs once a
 * day at [DigestMapping.DIGEST_TIME] local time.
 */
@HiltWorker
class DigestWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val notificationDao: NotificationDao,
    private val laneRepository: LaneRepository,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val now = System.currentTimeMillis()
        val rows = try {
            notificationDao.capturedSince(now - DigestMapping.WINDOW_MS, applicationContext.packageName, ROW_LIMIT)
        } catch (e: Exception) {
            Log.e(TAG, "digest query failed", e)
            return Result.retry()
        }
        val laneNames = try {
            laneRepository.getLanes().associate { it.id to it.name }
        } catch (e: Exception) {
            Log.w(TAG, "lanes unavailable; digest lanes show as Unfiled", e)
            emptyMap()
        }
        val digest = DigestBuilder.build(rows.map(DigestMapping::toItem), laneNames)
        if (rows.size >= ROW_LIMIT) Log.w(TAG, "digest capped at $ROW_LIMIT rows")
        val posted = post(digest.title, digest.lines)
        Log.i(TAG, "digest posted=$posted at=$now items=${digest.itemCount} rows=${rows.size} empty=${digest.isEmpty}")
        // A missing permission will not fix itself by retrying; tomorrow's run tries again.
        return Result.success()
    }

    private fun post(title: String, lines: List<String>): Boolean {
        val context = applicationContext
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) {
            Log.w(TAG, "digest skipped: notifications disabled for Doorman")
            return false
        }
        ensureChannel(context)
        val style = NotificationCompat.InboxStyle()
        lines.forEach(style::addLine)
        val notification = NotificationCompat.Builder(context, DigestMapping.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_agenda)
            .setContentTitle(title)
            .setContentText(lines.firstOrNull())
            .setStyle(style)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(archiveIntent(context))
            .build()
        return try {
            manager.notify(DigestMapping.NOTIFICATION_ID, notification)
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "digest post denied", e)
            false
        }
    }

    private fun archiveIntent(context: Context): PendingIntent {
        val intent = Intent(Intent.ACTION_VIEW, ArchiveLink.uri())
            .setPackage(context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            context,
            DigestMapping.NOTIFICATION_ID,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    companion object {
        private const val TAG = "Digest"
        private const val ROW_LIMIT = 2000
        const val WORK_NAME = "daily_digest"

        fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(DigestMapping.CHANNEL_ID) != null) return
            val channel = NotificationChannel(DigestMapping.CHANNEL_ID, "Daily digest", NotificationManager.IMPORTANCE_LOW)
                .apply {
                    description = "One summary a day of what Doorman caught"
                    setShowBadge(false)
                }
            nm.createNotificationChannel(channel)
        }

        /** Enqueues the daily pass at the next [DigestMapping.DIGEST_TIME]; keeps an existing schedule. */
        fun schedule(context: Context, now: Long = System.currentTimeMillis()) {
            val delay = DigestMapping.delayUntilNext(now, ZoneId.systemDefault())
            val request = PeriodicWorkRequestBuilder<DigestWorker>(1, TimeUnit.DAYS)
                .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
            Log.d(TAG, "digest scheduled daily, first in ${delay}ms")
        }
    }
}
