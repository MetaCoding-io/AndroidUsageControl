package com.usagecontrol.service.notification

import android.content.Context
import android.util.Log
import com.usagecontrol.core.database.LaneRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * App-start wiring for mirrors (R014): schedules the decay safety-net pass and the daily
 * digest (R016), and keeps the per-lane mirror channels in step with the lanes table
 * (rename, recolour, policy change, delete). Call [start] once from Application.onCreate.
 */
@Singleton
class MirrorStartup @Inject constructor(
    @ApplicationContext private val context: Context,
    private val laneRepository: LaneRepository,
    private val mirrorPoster: MirrorPoster,
) {
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> Log.e(TAG, "mirror startup failed", e) },
    )
    @Volatile private var started = false

    fun start() {
        if (started) return
        started = true
        try {
            MirrorDecayWorker.schedulePeriodic(context)
        } catch (e: IllegalStateException) {
            // WorkManager not initialised (e.g. a test Application); decay still runs from capture scheduling.
            Log.w(TAG, "decay periodic pass not scheduled", e)
        }
        try {
            DigestWorker.schedule(context)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "daily digest not scheduled", e)
        }
        scope.launch {
            laneRepository.lanes
                .distinctUntilChanged()
                .catch { e -> Log.w(TAG, "lane flow failed; mirror channels not synced", e) }
                .collect { lanes ->
                    // An empty table means not yet seeded; deleting every channel would drop shown mirrors.
                    if (lanes.isEmpty()) return@collect
                    try {
                        mirrorPoster.ensureLaneChannels(lanes)
                    } catch (e: RuntimeException) {
                        Log.w(TAG, "ensureLaneChannels failed for ${lanes.size} lanes", e)
                    }
                }
        }
    }

    private companion object {
        const val TAG = "Mirror"
    }
}
