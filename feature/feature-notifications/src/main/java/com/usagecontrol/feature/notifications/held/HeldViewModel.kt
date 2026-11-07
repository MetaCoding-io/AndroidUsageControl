package com.usagecontrol.feature.notifications.held

import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.usagecontrol.core.common.MirrorActions
import com.usagecontrol.core.database.LaneRepository
import com.usagecontrol.core.database.dao.NotificationDao
import com.usagecontrol.core.model.Lane
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** One held notification row on the Held page. */
data class HeldRowUi(val id: Long, val appName: String, val title: String?, val text: String?, val timestamp: Long)

data class HeldUiState(
    val loading: Boolean = true,
    val laneId: Long? = null,
    val lane: Lane? = null,
    val rows: List<HeldRowUi> = emptyList(),
    /** When the held rows are due (the lane's next batch); null when nothing is held. */
    val nextAt: Long? = null,
    val delivering: Boolean = false,
    val delivered: Int? = null,
)

/**
 * A Batched lane's held notifications (S03), opened by the batch summary's Open action
 * (`doorman://batch/<laneId>`), with Deliver all.
 */
@HiltViewModel
class HeldViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    notificationDao: NotificationDao,
    private val laneRepository: LaneRepository,
    private val mirrorActions: MirrorActions,
) : ViewModel() {

    private val laneId: Long? = savedStateHandle.get<Long>("laneId")?.takeIf { it > 0 }
    private val lane = MutableStateFlow<Lane?>(null)
    private val delivering = MutableStateFlow(false)
    private val delivered = MutableStateFlow<Int?>(null)

    init {
        Log.i(TAG, "held page opened lane=$laneId")
        if (laneId != null) viewModelScope.launch { lane.value = laneRepository.getLane(laneId) }
    }

    private val rows = (laneId?.let { notificationDao.heldForLaneFlow(it) } ?: flowOf(emptyList()))
        .map { list -> list.map { HeldRowUi(it.id, it.appName, it.title, it.text, it.timestamp) } to list.mapNotNull { it.heldUntil }.minOrNull() }
        .catch { e ->
            Log.e(TAG, "heldForLaneFlow failed", e)
            emit(emptyList<HeldRowUi>() to null)
        }

    val uiState: StateFlow<HeldUiState> =
        combine(rows, lane, delivering, delivered) { (list, next), l, busy, done ->
            HeldUiState(false, laneId, l, list, next, busy, done)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), HeldUiState(laneId = laneId))

    fun deliverAll() {
        val id = laneId ?: return
        if (delivering.value) return
        delivering.value = true
        viewModelScope.launch {
            try {
                delivered.value = mirrorActions.deliverHeld(id)
                Log.i(TAG, "held page deliver-all lane=$id delivered=${delivered.value}")
            } catch (e: Exception) {
                Log.e(TAG, "deliver-all failed lane=$id", e)
            } finally {
                delivering.value = false
            }
        }
    }

    private companion object {
        const val TAG = "Batch"
    }
}
