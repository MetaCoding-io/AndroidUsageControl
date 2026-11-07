package com.usagecontrol.feature.notifications.stats

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.usagecontrol.core.database.LaneRepository
import com.usagecontrol.core.database.dao.NotificationDao
import com.usagecontrol.core.database.dao.UsageDao
import com.usagecontrol.core.rules.StatsAggregator
import com.usagecontrol.core.rules.StatsEvent
import com.usagecontrol.core.rules.StatsPeriod
import com.usagecontrol.core.rules.TrendRow
import com.usagecontrol.core.rules.UsageDay
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject

/** Comparison window for the dashboard. */
enum class StatsRange(val days: Int, val label: String, val previousLabel: String) {
    WEEK(7, "This week", "last week"),
    MONTH(28, "Last 28 days", "the 28 days before"),
}

data class StatsUiState(
    val loading: Boolean = true,
    val range: StatsRange = StatsRange.WEEK,
    val period: StatsPeriod? = null,
    val volume: List<Int> = emptyList(),
    val previousVolume: List<Int> = emptyList(),
    val total: TrendRow? = null,
    val heatmap: List<List<Int>> = emptyList(),
    val lanes: List<TrendRow> = emptyList(),
    /** Lane id (as TrendRow.key) to ARGB colour. */
    val laneColors: Map<String, Int> = emptyMap(),
    val apps: List<TrendRow> = emptyList(),
    /** Null when no usage_records exist in either period (usage access off or never collected). */
    val usage: List<Long>? = null,
    val previousUsage: List<Long> = emptyList(),
    val usageTotal: TrendRow? = null,
)

/** Stats dashboard (R007): notification volume, heatmap, lane/app trends and screen time vs the previous period. */
@HiltViewModel
class StatsViewModel @Inject constructor(
    notificationDao: NotificationDao,
    private val usageDao: UsageDao,
    laneRepository: LaneRepository,
    @ApplicationContext context: Context,
) : ViewModel() {

    private val zone: ZoneId = ZoneId.systemDefault()
    private val range = MutableStateFlow(StatsRange.WEEK)
    private val ownPackage = context.packageName

    @OptIn(ExperimentalCoroutinesApi::class)
    private val events = range.flatMapLatest { r ->
        val period = StatsPeriod.endingOn(LocalDate.now(zone), r.days)
        notificationDao.statsEventsFlow(period.previous.startMillis(zone), ownPackage)
    }.catch { e ->
        Log.e(TAG, "statsEventsFlow failed", e)
        emit(emptyList())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val usage = range.flatMapLatest { r ->
        flow {
            val period = StatsPeriod.endingOn(LocalDate.now(zone), r.days)
            val rows = usageDao.getDailyTotals(period.previous.start.format(ISO), period.endExclusive.minusDays(1).format(ISO))
            emit(rows.mapNotNull { row -> runCatching { UsageDay(LocalDate.parse(row.date, ISO), row.totalMs) }.getOrNull() })
        }
    }.catch { e ->
        Log.e(TAG, "usage totals failed", e)
        emit(emptyList())
    }

    private val lanes = laneRepository.lanes.catch { e ->
        Log.e(TAG, "lanes failed", e)
        emit(emptyList())
    }

    val uiState: StateFlow<StatsUiState> = combine(range, events, usage, lanes) { r, rows, usageDays, ls ->
        val period = StatsPeriod.endingOn(LocalDate.now(zone), r.days)
        val evs = rows.map { StatsEvent(it.timestamp, it.packageName, it.appName, it.laneId) }
        val hasUsage = usageDays.any { it.totalMs > 0 }
        StatsUiState(
            loading = false,
            range = r,
            period = period,
            volume = StatsAggregator.dailyVolume(evs, period, zone),
            previousVolume = StatsAggregator.dailyVolume(evs, period.previous, zone),
            total = StatsAggregator.totalTrend(evs, period, zone),
            heatmap = StatsAggregator.heatmap(evs, zone, period),
            lanes = StatsAggregator.laneTrend(evs, period, zone, ls.associate { it.id to it.name }),
            laneColors = ls.associate { it.id.toString() to it.colorArgb },
            apps = StatsAggregator.topAppTrend(evs, period, zone),
            usage = if (hasUsage) StatsAggregator.dailyUsage(usageDays, period) else null,
            previousUsage = StatsAggregator.dailyUsage(usageDays, period.previous),
            usageTotal = if (hasUsage) StatsAggregator.usageTrend(usageDays, period) else null,
        )
    }.onEach { s ->
        Log.i(
            TAG,
            "stats range=${s.range} total=${s.total?.current}/${s.total?.previous} lanes=${s.lanes.size} " +
                "apps=${s.apps.map { it.label }} heat=${s.heatmap.sumOf { it.sum() }} usageMs=${s.usageTotal?.current}",
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), StatsUiState())

    fun setRange(value: StatsRange) {
        range.value = value
    }

    private companion object {
        const val TAG = "Stats"
        val ISO: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE
    }
}
