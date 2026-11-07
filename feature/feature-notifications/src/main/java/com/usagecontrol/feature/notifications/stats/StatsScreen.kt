package com.usagecontrol.feature.notifications.stats

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.usagecontrol.core.rules.StatsAggregator
import com.usagecontrol.core.rules.TrendRow
import java.time.format.TextStyle
import java.util.Locale

/** Stats dashboard (R007), reached from the Now tab. Charts are plain Canvas. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatsScreen(onNavigateBack: () -> Unit, viewModel: StatsViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    Column(modifier = Modifier.fillMaxSize().testTag("stats")) {
        TopAppBar(
            title = { Text("Stats") },
            navigationIcon = {
                IconButton(onClick = onNavigateBack, modifier = Modifier.testTag("stats_back")) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
            },
        )
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatsRange.entries.forEach { r ->
                    FilterChip(
                        selected = state.range == r,
                        onClick = { viewModel.setRange(r) },
                        label = { Text(r.label) },
                        modifier = Modifier.testTag("stats_range_${r.name}"),
                    )
                }
            }
            if (state.loading) return@Column
            VolumeCard(state)
            HeatmapCard(state.heatmap)
            TrendCard(
                title = "By lane",
                rows = state.lanes,
                previousLabel = state.range.previousLabel,
                colorFor = { row -> state.laneColors[row.key]?.let(::Color) },
                tag = "stats_lanes",
            )
            TrendCard(
                title = "Top apps",
                rows = state.apps,
                previousLabel = state.range.previousLabel,
                colorFor = { null },
                tag = "stats_apps",
            )
            UsageCard(state)
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun StatsCard(title: String, tag: String, subtitle: String? = null, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().testTag(tag),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            subtitle?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
private fun VolumeCard(state: StatsUiState) {
    val total = state.total ?: return
    StatsCard(
        title = "Notifications",
        tag = "stats_volume",
        subtitle = "${total.current} ${state.range.label.lowercase()} · ${StatsAggregator.changeLabel(total)} vs ${state.range.previousLabel} (${total.previous})",
    ) {
        PairedBars(
            current = state.volume.map { it.toFloat() },
            previous = state.previousVolume.map { it.toFloat() },
            color = MaterialTheme.colorScheme.primary,
        )
        AxisLabels(dayLabels(state))
        Legend(MaterialTheme.colorScheme.primary, state.range.label, state.range.previousLabel)
    }
}

@Composable
private fun HeatmapCard(grid: List<List<Int>>) {
    if (grid.isEmpty()) return
    val max = StatsAggregator.heatmapMax(grid)
    val hot = MaterialTheme.colorScheme.primary
    val empty = MaterialTheme.colorScheme.surfaceContainerHighest
    StatsCard(title = "When they arrive", tag = "stats_heatmap", subtitle = "Hour of day by weekday, brighter = more") {
        Row {
            Column(Modifier.width(28.dp)) {
                StatsAggregator.WEEKDAYS.forEach { d ->
                    Box(Modifier.height(16.dp), contentAlignment = Alignment.CenterStart) {
                        Text(
                            d.getDisplayName(TextStyle.SHORT, Locale.getDefault()).take(2),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Canvas(Modifier.weight(1f).height(16.dp * 7)) {
                val gap = 1.5.dp.toPx()
                val cw = size.width / 24f
                val ch = size.height / 7f
                grid.forEachIndexed { r, row ->
                    row.forEachIndexed { h, v ->
                        val color = if (v == 0) empty else hot.copy(alpha = 0.18f + 0.82f * v / max)
                        drawRoundRect(
                            color = color,
                            topLeft = Offset(h * cw + gap / 2, r * ch + gap / 2),
                            size = Size(cw - gap, ch - gap),
                            cornerRadius = CornerRadius(2.dp.toPx()),
                        )
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 28.dp, top = 4.dp)) {
            listOf("0", "6", "12", "18", "23").forEachIndexed { i, l ->
                Text(
                    l,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                    textAlign = if (i == 4) TextAlign.End else TextAlign.Start,
                )
            }
        }
    }
}

@Composable
private fun TrendCard(
    title: String,
    rows: List<TrendRow>,
    previousLabel: String,
    colorFor: (TrendRow) -> Color?,
    tag: String,
) {
    StatsCard(title = title, tag = tag, subtitle = "vs $previousLabel") {
        if (rows.isEmpty()) {
            Text("No notifications yet", style = MaterialTheme.typography.bodyMedium)
            return@StatsCard
        }
        val max = rows.maxOf { maxOf(it.current, it.previous) }.coerceAtLeast(1L).toFloat()
        rows.forEach { row ->
            val color = colorFor(row) ?: MaterialTheme.colorScheme.primary
            TrendBarRow(row, color, max, Modifier.testTag("${tag}_${row.key}"))
        }
    }
}

@Composable
private fun TrendBarRow(row: TrendRow, color: Color, max: Float, modifier: Modifier = Modifier) {
    val ghost = MaterialTheme.colorScheme.outline
    Column(modifier.padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(color))
            Text(
                row.label,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f).padding(start = 8.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text("${row.current}", style = MaterialTheme.typography.labelLarge)
            Text(
                StatsAggregator.changeLabel(row),
                style = MaterialTheme.typography.labelMedium,
                color = changeColor(row),
                modifier = Modifier.width(56.dp),
                textAlign = TextAlign.End,
            )
        }
        Canvas(Modifier.fillMaxWidth().height(10.dp).padding(start = 16.dp, top = 2.dp)) {
            val h = size.height / 2
            drawRoundRect(color, Offset.Zero, Size(size.width * row.current / max, h - 1f), CornerRadius(2f))
            drawRoundRect(ghost, Offset(0f, h), Size(size.width * row.previous / max, h - 1f), CornerRadius(2f))
        }
    }
}

@Composable
private fun UsageCard(state: StatsUiState) {
    val usage = state.usage
    val total = state.usageTotal
    if (usage == null || total == null) {
        StatsCard(title = "Screen time", tag = "stats_usage") {
            Text(
                "No screen-time data yet. Grant usage access to compare screen time.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    val tertiary = MaterialTheme.colorScheme.tertiary
    StatsCard(
        title = "Screen time",
        tag = "stats_usage",
        subtitle = "${formatDuration(total.current)} · ${StatsAggregator.changeLabel(total)} vs ${state.range.previousLabel} (${formatDuration(total.previous)})",
    ) {
        PairedBars(
            current = usage.map { it.toFloat() },
            previous = state.previousUsage.map { it.toFloat() },
            color = tertiary,
        )
        AxisLabels(dayLabels(state))
        Legend(tertiary, state.range.label, state.range.previousLabel)
    }
}

/** Day-by-day bars for the current period, each with its previous-period counterpart as a ghost bar. */
@Composable
private fun PairedBars(current: List<Float>, previous: List<Float>, color: Color) {
    if (current.isEmpty()) return
    val ghost = MaterialTheme.colorScheme.outline
    val baseline = MaterialTheme.colorScheme.outlineVariant
    Canvas(Modifier.fillMaxWidth().height(120.dp)) {
        val max = (current + previous).maxOrNull()?.coerceAtLeast(1f) ?: 1f
        val slot = size.width / current.size
        val bar = (slot * 0.36f).coerceAtLeast(1f)
        current.forEachIndexed { i, v ->
            val x = i * slot + slot * 0.12f
            val p = previous.getOrNull(i) ?: 0f
            val ph = size.height * p / max
            drawRoundRect(ghost, Offset(x, size.height - ph), Size(bar, ph), CornerRadius(2f))
            val ch = size.height * v / max
            drawRoundRect(color, Offset(x + bar, size.height - ch), Size(bar, ch), CornerRadius(2f))
        }
        drawLine(baseline, Offset(0f, size.height), Offset(size.width, size.height), strokeWidth = 1.dp.toPx())
    }
}

@Composable
private fun AxisLabels(labels: List<String>) {
    if (labels.isEmpty()) return
    Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        labels.forEach {
            Text(
                it,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.Center,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun Legend(color: Color, current: String, previous: String) {
    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Text(current, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(start = 4.dp, end = 12.dp))
        Box(Modifier.size(8.dp).clip(CircleShape).background(MaterialTheme.colorScheme.outline))
        Text(previous.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(start = 4.dp))
    }
}

/** Weekday initials for a week; for longer ranges one start-date label per week (each spans 7 bars). */
private fun dayLabels(state: StatsUiState): List<String> {
    val period = state.period ?: return emptyList()
    if (period.days <= 7) {
        return (0 until period.days).map { i ->
            period.start.plusDays(i.toLong()).dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()).take(2)
        }
    }
    return (0 until period.days step 7).map { i ->
        val d = period.start.plusDays(i.toLong())
        "${d.dayOfMonth}/${d.monthValue}"
    }
}

@Composable
private fun changeColor(row: TrendRow): Color = when {
    row.current > row.previous -> MaterialTheme.colorScheme.primary
    row.current < row.previous -> MaterialTheme.colorScheme.tertiary
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

private fun formatDuration(ms: Long): String {
    val minutes = ms / 60_000
    return if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m" else "${minutes}m"
}
