package com.usagecontrol.feature.notifications.archive

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.usagecontrol.core.common.TimeUtils
import com.usagecontrol.core.ui.component.EmptyState
import com.usagecontrol.core.ui.component.NotificationRow
import com.usagecontrol.feature.notifications.NotificationIcon
import com.usagecontrol.feature.notifications.lane
import kotlinx.coroutines.launch

/** Keyword page (R016): archived notifications mentioning a keyword, with "Make breakthrough for lane…". */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KeywordScreen(
    onNavigateBack: () -> Unit,
    viewModel: KeywordViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(viewModel) {
        viewModel.messages.collect { msg ->
            launch {
                snackbarHostState.showSnackbar(
                    message = msg.text,
                    duration = if (msg.isError) SnackbarDuration.Long else SnackbarDuration.Short,
                    withDismissAction = msg.isError,
                )
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize().testTag("keyword")) {
        Column(modifier = Modifier.fillMaxSize()) {
            TopAppBar(
                title = { Text(state.keyword?.let { "“$it”" } ?: "Keyword") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack, modifier = Modifier.testTag("keyword_back")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (state.keyword != null) BreakthroughMenu(state, viewModel::toggleBreakthrough)
                },
            )
            KeywordList(state)
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter).testTag("keyword_snackbar"),
        )
    }
}

@Composable
private fun BreakthroughMenu(state: KeywordUiState, onToggle: (Long) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(
            onClick = { open = true },
            enabled = !state.saving && state.lanes.isNotEmpty(),
            modifier = Modifier.testTag("keyword_breakthrough"),
        ) { Text("Make breakthrough for lane…") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            state.lanes.forEach { item ->
                DropdownMenuItem(
                    text = { Text(item.lane.name) },
                    leadingIcon = {
                        if (item.hasKeyword) Icon(Icons.Default.Check, contentDescription = "Already a breakthrough")
                    },
                    onClick = { open = false; onToggle(item.lane.id) },
                    modifier = Modifier.testTag("keyword_lane_${item.lane.id}"),
                )
            }
        }
    }
}

@Composable
private fun KeywordList(state: KeywordUiState) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("keyword_list"),
        contentPadding = PaddingValues(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val active = state.lanes.filter { it.hasKeyword }
        if (active.isNotEmpty()) {
            item(key = "active") {
                Text(
                    "Breaks through: ${active.joinToString(", ") { it.lane.name }}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag("keyword_active"),
                )
            }
        }

        if (state.rows.isEmpty() && !state.loading) {
            item(key = "empty") {
                EmptyState(
                    message = if (state.keyword == null) "That isn't a keyword Doorman can match." else "Nothing in the Archive mentions this.",
                    modifier = Modifier.padding(vertical = 32.dp).testTag("keyword_empty"),
                )
            }
        }

        items(state.rows, key = { it.record.id }) { row ->
            val record = row.record
            Column(modifier = Modifier.padding(horizontal = 4.dp).testTag("keyword_row")) {
                NotificationRow(
                    lane = record.lane,
                    appName = record.appName,
                    title = record.title?.takeIf { it.isNotBlank() } ?: record.appName,
                    text = record.text,
                    time = TimeUtils.formatDisplay(row.removedAt),
                    unread = false,
                    icon = { NotificationIcon(record) },
                    onClick = null,
                )
                Text(
                    text = row.reason,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 12.dp),
                )
            }
        }

        if (state.truncated) {
            item(key = "truncated") {
                Text(
                    "Showing matches among the most recent archived notifications.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
    }
}
