package com.usagecontrol.feature.notifications.archive

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.usagecontrol.core.common.MirrorActions
import com.usagecontrol.core.database.LaneRepository
import com.usagecontrol.core.database.dao.AppInfo
import com.usagecontrol.core.database.dao.NotificationDao
import com.usagecontrol.core.database.toModel
import com.usagecontrol.core.model.Lane
import com.usagecontrol.core.model.NotificationRecord
import com.usagecontrol.core.rules.ArchiveFilter
import com.usagecontrol.core.rules.ArchivePolicy
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** One archived row with its removal label (from ArchivePolicy, which needs mirrorState) and keyword chips. */
data class ArchiveRowUi(
    val record: NotificationRecord,
    val reason: String,
    val removedAt: Long,
    val keywords: List<String> = emptyList(),
)

data class ArchiveUiState(
    val loading: Boolean = true,
    val query: String = "",
    val laneId: Long? = null,
    val packageName: String? = null,
    val lanes: List<Lane> = emptyList(),
    val apps: List<AppInfo> = emptyList(),
    val rows: List<ArchiveRowUi> = emptyList(),
    val selected: Set<Long> = emptySet(),
    val restoring: Boolean = false,
    /** True when the row cap was hit, so older matches are not shown. */
    val truncated: Boolean = false,
) {
    val selecting: Boolean get() = selected.isNotEmpty()
}

data class ArchiveMessage(val text: String, val isError: Boolean)

/** Searchable Archive of removed notifications with single and batch restore (R016). */
@HiltViewModel
class ArchiveViewModel @Inject constructor(
    private val notificationDao: NotificationDao,
    private val mirrorActions: MirrorActions,
    laneRepository: LaneRepository,
) : ViewModel() {

    private val query = MutableStateFlow("")
    private val laneId = MutableStateFlow<Long?>(null)
    private val packageName = MutableStateFlow<String?>(null)
    private val selected = MutableStateFlow<Set<Long>>(emptySet())
    private val restoring = MutableStateFlow(false)

    private data class Query(val filter: ArchiveFilter, val laneId: Long?, val packageName: String?)

    @OptIn(kotlinx.coroutines.FlowPreview::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val rows: Flow<Pair<List<ArchiveRowUi>, Boolean>> =
        combine(query.debounce(SEARCH_DEBOUNCE_MS), laneId, packageName) { q, lane, pkg ->
            Query(
                ArchiveFilter(q, laneIds = setOfNotNull(lane), packages = setOfNotNull(pkg)),
                lane,
                pkg,
            )
        }.distinctUntilChanged().flatMapLatest { q ->
            notificationDao.archiveFlow(sqlTerm(q.filter), q.laneId, q.packageName, ROW_LIMIT).map { list ->
                val matched = list.filter { q.filter.matches(it) }.map { e ->
                    ArchiveRowUi(
                        e.toModel(),
                        ArchivePolicy.reasonLabel(e),
                        e.removedAt ?: e.actionTimestamp ?: e.timestamp,
                        rowKeywords(e.title, e.text),
                    )
                }
                matched to (list.size >= ROW_LIMIT)
            }
        }.catch { e ->
            Log.e(TAG, "archiveFlow failed", e)
            emit(emptyList<ArchiveRowUi>() to false)
        }

    private val apps = notificationDao.archivedAppsFlow().catch { e ->
        Log.e(TAG, "archivedAppsFlow failed", e)
        emit(emptyList())
    }

    private val lanes = laneRepository.lanes.catch { e ->
        Log.e(TAG, "lanes failed", e)
        emit(emptyList())
    }

    private val filters = combine(query, laneId, packageName) { q, l, p -> Triple(q, l, p) }
    private val selection = combine(selected, restoring) { s, r -> s to r }

    val uiState: StateFlow<ArchiveUiState> =
        combine(rows, filters, lanes, apps, selection) { (list, truncated), (q, l, p), ls, ap, (sel, busy) ->
            // Drop selections the current filter hides so Restore (n) matches what is on screen.
            val visibleSel = sel.retainVisible(list.map { it.record.id })
            ArchiveUiState(
                loading = false,
                query = q,
                laneId = l,
                packageName = p,
                lanes = ls,
                apps = ap,
                rows = list,
                selected = visibleSel,
                restoring = busy,
                truncated = truncated,
            )
        }.onEach { s ->
            Log.d(TAG, "state: rows=${s.rows.size} q='${s.query}' lane=${s.laneId} pkg=${s.packageName} selected=${s.selected.size}")
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ArchiveUiState())

    private val _messages = Channel<ArchiveMessage>(Channel.BUFFERED)
    val messages: Flow<ArchiveMessage> = _messages.receiveAsFlow()

    fun setQuery(value: String) {
        query.value = value
    }

    fun setLane(id: Long?) {
        laneId.value = id
    }

    fun setPackage(pkg: String?) {
        packageName.value = pkg
    }

    fun toggleSelected(id: Long) {
        selected.value = selected.value.toggle(id)
    }

    fun clearSelection() {
        selected.value = emptySet()
    }

    fun selectAllVisible() {
        selected.value = uiState.value.rows.mapTo(LinkedHashSet()) { it.record.id }
    }

    /** Restores one row as a Doorman mirror. */
    fun restore(id: Long) = restoreIds(listOf(id))

    /** Restores every selected (visible) row, one mirror each. */
    fun restoreSelected() = restoreIds(uiState.value.selected.toList())

    private fun restoreIds(ids: List<Long>) {
        if (ids.isEmpty() || restoring.value) return
        restoring.value = true
        viewModelScope.launch {
            var tally = RestoreTally()
            try {
                // Rows pruned by retention since the list was drawn count as missing.
                val present = try {
                    notificationDao.getByIds(ids).mapTo(HashSet()) { it.id }
                } catch (e: Exception) {
                    Log.w(TAG, "getByIds failed; restoring blind", e)
                    ids.toHashSet()
                }
                for (id in ids) {
                    val result = if (id !in present) {
                        MirrorActions.RestoreResult.NOT_FOUND
                    } else {
                        try {
                            mirrorActions.restore(id)
                        } catch (e: Exception) {
                            Log.w(TAG, "restore id=$id: threw", e)
                            MirrorActions.RestoreResult.FAILED
                        }
                    }
                    if (result != MirrorActions.RestoreResult.RESTORED) Log.w(TAG, "restore id=$id: $result")
                    tally += result
                }
            } finally {
                restoring.value = false
            }
            Log.i(
                TAG,
                "restore requested=${ids.size} restored=${tally.restored} failed=${tally.failed} missing=${tally.missing}",
            )
            if (tally.restored > 0) selected.value = selected.value - ids.toSet()
            _messages.send(ArchiveMessage(tally.message(), tally.isError))
        }
    }

    private companion object {
        const val TAG = "Archive"
        const val ROW_LIMIT = 500
        const val SEARCH_DEBOUNCE_MS = 200L
    }
}
