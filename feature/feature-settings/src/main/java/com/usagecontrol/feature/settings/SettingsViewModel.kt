package com.usagecontrol.feature.settings

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.usagecontrol.core.database.dao.LaneDao
import com.usagecontrol.core.database.dao.NotificationDao
import com.usagecontrol.core.database.dao.RuleDao
import com.usagecontrol.core.rules.ArchiveExport
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val notificationDao: NotificationDao,
    private val laneDao: LaneDao,
    private val ruleDao: RuleDao,
    private val retentionCleaner: RetentionCleaner,
) : ViewModel() {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("usage_control_settings", Context.MODE_PRIVATE)

    private val _retentionDays = MutableStateFlow(prefs.getInt(KEY_RETENTION_DAYS, 30))
    val retentionDays: StateFlow<Int> = _retentionDays

    private val _notificationCount = MutableStateFlow(0)
    val notificationCount: StateFlow<Int> = _notificationCount

    private val _ruleCount = MutableStateFlow(0)
    val ruleCount: StateFlow<Int> = _ruleCount

    private val _cleanupResult = MutableStateFlow<String?>(null)
    val cleanupResult: StateFlow<String?> = _cleanupResult

    private val _exportResult = MutableStateFlow<String?>(null)
    val exportResult: StateFlow<String?> = _exportResult

    private val _autoCleanupEnabled = MutableStateFlow(prefs.getBoolean(KEY_AUTO_CLEANUP, true))
    val autoCleanupEnabled: StateFlow<Boolean> = _autoCleanupEnabled

    init {
        refreshCounts()
        if (_autoCleanupEnabled.value) {
            scheduleAutoCleanup()
        }
    }

    fun setRetentionDays(days: Int) {
        _retentionDays.value = days
        prefs.edit().putInt(KEY_RETENTION_DAYS, days).apply()
    }

    fun setAutoCleanupEnabled(enabled: Boolean) {
        _autoCleanupEnabled.value = enabled
        prefs.edit().putBoolean(KEY_AUTO_CLEANUP, enabled).apply()
        if (enabled) {
            scheduleAutoCleanup()
        } else {
            cancelAutoCleanup()
        }
    }

    fun runCleanup() {
        viewModelScope.launch {
            val r = retentionCleaner.run(_retentionDays.value)
            _cleanupResult.value = "Cleaned up: ${r.notifications} notifications, ${r.usage} usage records, " +
                "${r.snapshots} snapshots, ${r.icons} icons"
            refreshCounts()
        }
    }

    /** Suggested file name for the Export archive document picker. */
    fun archiveExportFileName(now: Long = System.currentTimeMillis()): String =
        "doorman-archive-" + SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(now)) + ".json"

    /**
     * Writes every archived row as JSON ([ArchiveExport]: text only, no icons or intents) to
     * the document [uri] picked via ACTION_CREATE_DOCUMENT. Logged under tag Export.
     */
    fun exportArchive(uri: Uri) {
        viewModelScope.launch {
            _exportResult.value = try {
                val written = withContext(Dispatchers.IO) {
                    val rows = notificationDao.archivedForExport()
                    val laneNames = laneDao.getAll().associate { it.id to it.name }
                    val json = ArchiveExport.toJson(rows, laneNames, System.currentTimeMillis())
                    val out = context.contentResolver.openOutputStream(uri, "wt")
                        ?: error("no output stream for $uri")
                    out.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                    rows.size
                }
                Log.i(EXPORT_TAG, "rows written=$written uri=$uri")
                "Exported $written archived notifications"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(EXPORT_TAG, "export failed uri=$uri", e)
                "Export failed: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun clearExportResult() {
        _exportResult.value = null
    }

    fun clearCleanupResult() {
        _cleanupResult.value = null
    }

    fun exportRulesJson(callback: (String) -> Unit) {
        viewModelScope.launch {
            val rules = ruleDao.getAll()
            val sb = StringBuilder()
            sb.appendLine("[")
            rules.forEachIndexed { index, rule ->
                sb.append("  {")
                sb.append("\"name\": \"${rule.name}\", ")
                sb.append("\"pillar\": \"${rule.pillar}\", ")
                sb.append("\"enabled\": ${rule.enabled}, ")
                sb.append("\"priority\": ${rule.priority}, ")
                sb.append("\"conditions\": ${rule.conditionsJson}, ")
                sb.append("\"actions\": ${rule.actionsJson}")
                sb.append("}")
                if (index < rules.size - 1) sb.appendLine(",")
            }
            sb.appendLine()
            sb.appendLine("]")
            callback(sb.toString())
        }
    }

    private fun scheduleAutoCleanup() {
        val request = PeriodicWorkRequestBuilder<CleanupWorker>(1, TimeUnit.DAYS)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            CleanupWorker.WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    private fun cancelAutoCleanup() {
        WorkManager.getInstance(context).cancelUniqueWork(CleanupWorker.WORK_NAME)
    }

    private fun refreshCounts() {
        viewModelScope.launch {
            _notificationCount.value = notificationDao.getCount()
            _ruleCount.value = ruleDao.getAll().size
        }
    }

    companion object {
        private const val KEY_RETENTION_DAYS = "retention_days"
        private const val KEY_AUTO_CLEANUP = "auto_cleanup_enabled"
        private const val EXPORT_TAG = "Export"
    }
}
