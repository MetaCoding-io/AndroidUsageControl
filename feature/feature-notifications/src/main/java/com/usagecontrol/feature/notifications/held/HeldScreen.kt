package com.usagecontrol.feature.notifications.held

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val CLOCK = DateTimeFormatter.ofPattern("EEE HH:mm")

/** Held notifications for one Batched lane (batch summary Open). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HeldScreen(onNavigateBack: () -> Unit, viewModel: HeldViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val laneColor = state.lane?.let { Color(it.colorArgb) } ?: MaterialTheme.colorScheme.primary
    Column(modifier = Modifier.fillMaxSize().testTag("held")) {
        TopAppBar(
            title = { Text("Held · ${state.lane?.name ?: "lane ${state.laneId ?: "?"}"}") },
            navigationIcon = {
                IconButton(onClick = onNavigateBack, modifier = Modifier.testTag("held_back")) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
            },
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(laneColor))
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(
                    text = when (state.rows.size) {
                        0 -> if (state.delivered != null) "Delivered ${state.delivered}" else "Nothing held"
                        1 -> "1 notification held"
                        else -> "${state.rows.size} notifications held"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.testTag("held_count"),
                )
                state.nextAt?.let {
                    Text(
                        "Next batch ${Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(CLOCK)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (state.rows.isNotEmpty()) {
                Button(
                    onClick = viewModel::deliverAll,
                    enabled = !state.delivering,
                    modifier = Modifier.testTag("held_deliver_all"),
                ) { Text("Deliver all") }
            }
        }
        LazyColumn(
            contentPadding = PaddingValues(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.testTag("held_list"),
        ) {
            items(state.rows, key = { it.id }) { row ->
                ListItem(
                    overlineContent = { Text(row.appName) },
                    headlineContent = { Text(row.title ?: row.appName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = row.text?.let { { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) } },
                    modifier = Modifier.testTag("held_row_${row.id}"),
                )
            }
        }
    }
}
