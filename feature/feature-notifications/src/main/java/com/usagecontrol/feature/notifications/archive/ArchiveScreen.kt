package com.usagecontrol.feature.notifications.archive

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import com.usagecontrol.feature.notifications.lanes.LaneChoiceChip
import kotlinx.coroutines.launch

/** Archive (R016): search every removed notification, filter by lane/app, restore one or many. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArchiveScreen(
    onNavigateBack: () -> Unit,
    onOpenKeyword: (String) -> Unit = {},
    viewModel: ArchiveViewModel = hiltViewModel(),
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

    Box(modifier = Modifier.fillMaxSize().testTag("archive")) {
        Column(modifier = Modifier.fillMaxSize()) {
            TopAppBar(
                title = { Text(if (state.selecting) "${state.selected.size} selected" else "Archive") },
                navigationIcon = {
                    if (state.selecting) {
                        IconButton(onClick = viewModel::clearSelection, modifier = Modifier.testTag("archive_clear_selection")) {
                            Icon(Icons.Default.Close, contentDescription = "Clear selection")
                        }
                    } else {
                        IconButton(onClick = onNavigateBack, modifier = Modifier.testTag("archive_back")) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    }
                },
                actions = {
                    if (state.selecting) {
                        TextButton(onClick = viewModel::selectAllVisible) { Text("All") }
                        TextButton(
                            onClick = viewModel::restoreSelected,
                            enabled = !state.restoring,
                            modifier = Modifier.testTag("archive_restore_selected"),
                        ) { Text("Restore (${state.selected.size})") }
                    }
                },
            )
            ArchiveList(state, viewModel, onOpenKeyword)
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter).testTag("archive_snackbar"),
        )
    }
}

@Composable
private fun ArchiveList(state: ArchiveUiState, viewModel: ArchiveViewModel, onOpenKeyword: (String) -> Unit) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("archive_list"),
        contentPadding = PaddingValues(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        item(key = "search") {
            SearchField(state.query, viewModel::setQuery)
        }
        item(key = "filters") {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppFilterChip(state, viewModel::setPackage)
                state.lanes.forEach { lane ->
                    LaneChoiceChip(
                        lane = lane,
                        selected = state.laneId == lane.id,
                        onClick = { viewModel.setLane(if (state.laneId == lane.id) null else lane.id) },
                    )
                }
            }
        }

        if (state.rows.isEmpty() && !state.loading) {
            item(key = "empty") {
                val filtered = state.query.isNotBlank() || state.laneId != null || state.packageName != null
                EmptyState(
                    message = if (filtered) "Nothing in the Archive matches." else "Nothing archived yet. Dismissed notifications land here.",
                    modifier = Modifier.padding(vertical = 32.dp).testTag("archive_empty"),
                )
            }
        }

        items(state.rows, key = { it.record.id }) { row ->
            ArchiveRow(
                row = row,
                selected = row.record.id in state.selected,
                selecting = state.selecting,
                restoring = state.restoring,
                onToggle = { viewModel.toggleSelected(row.record.id) },
                onRestore = { viewModel.restore(row.record.id) },
                onOpenKeyword = onOpenKeyword,
            )
        }

        if (state.truncated) {
            item(key = "truncated") {
                Text(
                    "Showing the most recent ${state.rows.size}. Search to find older ones.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
    }
}

@Composable
private fun ArchiveRow(
    row: ArchiveRowUi,
    selected: Boolean,
    selecting: Boolean,
    restoring: Boolean,
    onToggle: () -> Unit,
    onRestore: () -> Unit,
    onOpenKeyword: (String) -> Unit,
) {
    val record = row.record
    Row(
        modifier = Modifier.padding(start = 4.dp, end = 4.dp).testTag("archive_row"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = selected,
            onCheckedChange = { onToggle() },
            modifier = Modifier.testTag("archive_select"),
        )
        Column(modifier = Modifier.weight(1f)) {
            NotificationRow(
                lane = record.lane,
                appName = record.appName,
                title = record.title?.takeIf { it.isNotBlank() } ?: record.appName,
                text = record.text,
                time = TimeUtils.formatDisplay(row.removedAt),
                unread = false,
                icon = { NotificationIcon(record) },
                // In selection mode a tap toggles, like most multi-select lists.
                onClick = if (selecting) onToggle else null,
            )
            Text(
                text = row.reason,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 12.dp).testTag("archive_reason"),
            )
            if (row.keywords.isNotEmpty() && !selecting) {
                Row(
                    modifier = Modifier.padding(start = 8.dp).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    row.keywords.forEach { keyword ->
                        AssistChip(
                            onClick = { onOpenKeyword(keyword) },
                            label = { Text(keyword, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.height(28.dp).testTag("archive_keyword"),
                        )
                    }
                }
            }
        }
        IconButton(
            onClick = onRestore,
            enabled = !restoring,
            modifier = Modifier.testTag("archive_restore"),
        ) {
            Icon(Icons.Default.Restore, contentDescription = "Restore to shade")
        }
    }
}

@Composable
private fun AppFilterChip(state: ArchiveUiState, onSelect: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val label = state.packageName?.let { pkg -> state.apps.firstOrNull { it.packageName == pkg }?.appName ?: pkg } ?: "All apps"
    Box {
        FilterChip(
            selected = state.packageName != null,
            onClick = { open = true },
            label = { Text(label, maxLines = 1) },
            trailingIcon = { Icon(Icons.Default.ArrowDropDown, contentDescription = null) },
            modifier = Modifier.testTag("archive_app_filter"),
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("All apps") }, onClick = { open = false; onSelect(null) })
            state.apps.forEach { app ->
                DropdownMenuItem(
                    text = { Text(app.appName) },
                    onClick = { open = false; onSelect(app.packageName) },
                )
            }
        }
    }
}

@Composable
private fun SearchField(query: String, onQueryChange: (String) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("archive_search"),
        placeholder = { Text("Search the archive") },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(Icons.Default.Clear, contentDescription = "Clear search")
                }
            }
        },
        singleLine = true,
    )
}
