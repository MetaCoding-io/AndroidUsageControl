package com.usagecontrol.snooze

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.usagecontrol.core.common.MirrorActions
import com.usagecontrol.core.common.SnoozeLink
import com.usagecontrol.core.database.dao.NotificationDao
import com.usagecontrol.core.rules.SnoozePolicy
import com.usagecontrol.core.rules.SnoozePreset
import com.usagecontrol.core.ui.theme.DoormanTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject

/**
 * The Snooze picker for a Doorman mirror (R015), opened by the mirror's Snooze action via
 * `doorman://snooze/<rowId>`. Offers 1 hour, This evening, Tomorrow morning and a custom
 * time; the choice goes to [MirrorActions.snooze], which cancels the mirror and re-posts it
 * at that time. A floating window over whatever was showing; never part of the main task.
 */
@AndroidEntryPoint
class SnoozeActivity : ComponentActivity() {

    @Inject lateinit var mirrorActions: MirrorActions
    @Inject lateinit var notificationDao: NotificationDao

    private var rowId by mutableStateOf<Long?>(null)
    private var subject by mutableStateOf<String?>(null)
    private var busy by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!load(intent)) return
        setContent {
            DoormanTheme {
                SnoozePicker(
                    subject = subject,
                    busy = busy,
                    onPick = ::snooze,
                    onDismiss = ::finish,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        load(intent)
    }

    private fun load(intent: Intent?): Boolean {
        val id = SnoozeLink.rowId(intent?.data)
        if (id == null) {
            Log.w(TAG, "picker ignored: bad link ${intent?.dataString}")
            finish()
            return false
        }
        rowId = id
        Log.i(TAG, "picker opened row=$id")
        lifecycleScope.launch {
            val row = notificationDao.getById(id)
            subject = row?.let { listOfNotNull(it.appName.ifBlank { null }, it.title).joinToString(" · ") }
        }
        return true
    }

    private fun snooze(untilMillis: Long, label: String) {
        val id = rowId ?: return
        busy = true
        lifecycleScope.launch {
            val result = mirrorActions.snooze(id, untilMillis)
            Log.i(TAG, "picker row=$id choice='$label' until=$untilMillis: $result")
            val message = when (result) {
                MirrorActions.SnoozeResult.SNOOZED -> "Snoozed until ${formatUntil(untilMillis)}"
                MirrorActions.SnoozeResult.INVALID_TIME -> "Pick a time at least a minute ahead, within a week"
                MirrorActions.SnoozeResult.NOT_MIRRORED -> "This notification is no longer shown"
                MirrorActions.SnoozeResult.NOT_FOUND -> "This notification is gone"
                MirrorActions.SnoozeResult.FAILED -> "Couldn't snooze this notification"
            }
            Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
            busy = false
            if (result != MirrorActions.SnoozeResult.INVALID_TIME) finish()
        }
    }

    private companion object {
        const val TAG = "Snooze"
    }
}

private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())
private val DAY_TIME = DateTimeFormatter.ofPattern("EEE HH:mm", Locale.getDefault())

/** "14:32" today, "Sat 08:00" on another day. */
internal fun formatUntil(untilMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val at = Instant.ofEpochMilli(untilMillis).atZone(zone)
    return if (at.toLocalDate() == LocalDate.now(zone)) at.format(TIME) else at.format(DAY_TIME)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SnoozePicker(
    subject: String?,
    busy: Boolean,
    onPick: (untilMillis: Long, label: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val zone = remember { ZoneId.systemDefault() }
    val now = remember { System.currentTimeMillis() }
    var custom by remember { mutableStateOf(false) }

    if (custom) {
        val start = remember { Instant.ofEpochMilli(now + 5 * 60_000L).atZone(zone) }
        val state = rememberTimePickerState(initialHour = start.hour, initialMinute = start.minute, is24Hour = true)
        AlertDialog(
            onDismissRequest = onDismiss,
            modifier = Modifier.testTag("snooze_custom_dialog"),
            title = { Text("Snooze until") },
            text = { TimePicker(state = state) },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    modifier = Modifier.testTag("snooze_custom_confirm"),
                    onClick = {
                        val at = SnoozePolicy.customAt(state.hour, state.minute, System.currentTimeMillis(), zone)
                        onPick(at, "custom %02d:%02d".format(state.hour, state.minute))
                    },
                ) { Text("Snooze") }
            },
            dismissButton = { TextButton(onClick = { custom = false }) { Text("Back") } },
        )
        return
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("snooze_dialog"),
        icon = { Icon(Icons.Default.Schedule, contentDescription = null) },
        title = { Text("Snooze") },
        text = {
            Column {
                if (!subject.isNullOrBlank()) {
                    Text(
                        subject,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp),
                        maxLines = 2,
                    )
                }
                SnoozePreset.entries.forEach { preset ->
                    val at = SnoozePolicy.presetAt(preset, now, zone)
                    val label = SnoozePolicy.presetLabel(preset, now, zone)
                    PickerRow(label, formatUntil(at, zone), "snooze_preset_${preset.name}", enabled = !busy) {
                        onPick(SnoozePolicy.presetAt(preset, System.currentTimeMillis(), zone), label)
                    }
                }
                PickerRow("Pick a time…", null, "snooze_custom", enabled = !busy) { custom = true }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun PickerRow(label: String, detail: String?, tag: String, enabled: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().testTag(tag)) {
        ListItem(
            headlineContent = { Text(label) },
            trailingContent = detail?.let { { Text(it, style = MaterialTheme.typography.labelLarge) } },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}
