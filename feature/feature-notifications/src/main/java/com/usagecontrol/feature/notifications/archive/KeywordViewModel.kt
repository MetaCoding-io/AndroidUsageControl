package com.usagecontrol.feature.notifications.archive

import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.usagecontrol.core.database.LaneRepository
import com.usagecontrol.core.database.dao.NotificationDao
import com.usagecontrol.core.database.toModel
import com.usagecontrol.core.rules.ArchivePolicy
import com.usagecontrol.core.rules.BreakthroughKeywords
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class KeywordUiState(
    val loading: Boolean = true,
    /** Normalized keyword; null when the route argument is not a usable keyword. */
    val keyword: String? = null,
    val rows: List<ArchiveRowUi> = emptyList(),
    val lanes: List<LaneBreakthroughUi> = emptyList(),
    val saving: Boolean = false,
    val truncated: Boolean = false,
)

/** Keyword page (R016): archive rows mentioning one keyword, promotable to a lane breakthrough. */
@HiltViewModel
class KeywordViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val notificationDao: NotificationDao,
    private val laneRepository: LaneRepository,
) : ViewModel() {

    private val keyword: String? = pageKeyword(savedStateHandle.get<String>("keyword"))
    private val saving = MutableStateFlow(false)

    private val rows: Flow<Pair<List<ArchiveRowUi>, Boolean>> =
        if (keyword == null) {
            flowOf(emptyList<ArchiveRowUi>() to false)
        } else {
            notificationDao.archiveFlow(keywordSqlTerm(keyword), null, null, ROW_LIMIT).map { list ->
                // LIKE is a substring prefilter; keep only whole-keyword mentions.
                val matched = list.filter { mentionsKeyword(it.title, it.text, keyword) }.map { e ->
                    ArchiveRowUi(
                        e.toModel(),
                        ArchivePolicy.reasonLabel(e),
                        e.removedAt ?: e.actionTimestamp ?: e.timestamp,
                    )
                }
                matched to (list.size >= ROW_LIMIT)
            }.catch { e ->
                Log.e(TAG, "keyword archiveFlow failed", e)
                emit(emptyList<ArchiveRowUi>() to false)
            }
        }

    private val lanes = laneRepository.lanes.catch { e ->
        Log.e(TAG, "lanes failed", e)
        emit(emptyList())
    }

    val uiState: StateFlow<KeywordUiState> =
        combine(rows, lanes, saving) { (list, truncated), ls, busy ->
            KeywordUiState(
                loading = false,
                keyword = keyword,
                rows = list,
                lanes = keyword?.let { laneBreakthroughs(ls, it) }.orEmpty(),
                saving = busy,
                truncated = truncated,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), KeywordUiState(keyword = keyword))

    private val _messages = Channel<ArchiveMessage>(Channel.BUFFERED)
    val messages: Flow<ArchiveMessage> = _messages.receiveAsFlow()

    /** Adds the keyword as a breakthrough on [laneId], or removes it when already there. */
    fun toggleBreakthrough(laneId: Long) {
        val k = keyword ?: return
        if (saving.value) return
        saving.value = true
        viewModelScope.launch {
            val message = try {
                val lane = laneRepository.getLane(laneId)
                if (lane == null) {
                    Log.w(TAG, "breakthrough keyword='$k' lane=$laneId: lane gone")
                    ArchiveMessage("That lane no longer exists", true)
                } else {
                    val had = BreakthroughKeywords.contains(lane.breakthroughsJson, k)
                    val json = if (had) {
                        BreakthroughKeywords.remove(lane.breakthroughsJson, k)
                    } else {
                        BreakthroughKeywords.add(lane.breakthroughsJson, k)
                    }
                    if (!laneRepository.setBreakthroughs(laneId, json)) {
                        ArchiveMessage("That lane no longer exists", true)
                    } else {
                        Log.i(TAG, "breakthrough keyword='$k' lane=$laneId ${if (had) "removed" else "added"}")
                        ArchiveMessage(
                            if (had) "\"$k\" no longer breaks through ${lane.name}" else "\"$k\" now breaks through ${lane.name}",
                            false,
                        )
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "breakthrough keyword='$k' lane=$laneId failed", e)
                ArchiveMessage("Couldn't update the lane", true)
            } finally {
                saving.value = false
            }
            _messages.send(message)
        }
    }

    private companion object {
        const val TAG = "Archive"
        const val ROW_LIMIT = 500
    }
}
