package com.usagecontrol.core.rules

import com.usagecontrol.core.database.entity.NotificationEntity

/**
 * Archive search filter (R016). Blank [query] matches everything; otherwise every
 * whitespace-separated term must appear (case-insensitive) in title, text, app name
 * or package. Empty [laneIds] / [packages] mean "any".
 */
data class ArchiveFilter(
    val query: String = "",
    val laneIds: Set<Long> = emptySet(),
    val packages: Set<String> = emptySet(),
) {
    val terms: List<String> = query.trim().lowercase().split(WS).filter { it.isNotEmpty() }

    val isEmpty: Boolean get() = terms.isEmpty() && laneIds.isEmpty() && packages.isEmpty()

    fun matches(
        title: String?,
        text: String?,
        appName: String?,
        packageName: String,
        laneId: Long?,
    ): Boolean {
        if (laneIds.isNotEmpty() && (laneId == null || laneId !in laneIds)) return false
        if (packages.isNotEmpty() && packageName !in packages) return false
        if (terms.isEmpty()) return true
        val haystack = listOfNotNull(title, text, appName, packageName).joinToString("\n").lowercase()
        return terms.all { haystack.contains(it) }
    }

    fun matches(row: NotificationEntity): Boolean =
        matches(row.title, row.text, row.appName, row.packageName, row.laneId)

    private companion object {
        val WS = Regex("\\s+")
    }
}

/** Pure archive rules: what counts as archived and how its removal is labelled. */
object ArchivePolicy {

    /** A row belongs in the Archive once it has left the shade or the user archived/dismissed it. */
    fun isArchived(removedAt: Long?, userAction: String?): Boolean =
        removedAt != null || userAction in ARCHIVED_ACTIONS

    fun isArchived(row: NotificationEntity): Boolean = isArchived(row.removedAt, row.userAction)

    /**
     * Human label for why a row is in the Archive. Doorman outcomes (blocked, decayed)
     * win over the raw listener reason, then the user's action, then the removal reason.
     */
    fun reasonLabel(removalReason: String?, userAction: String?, mirrorState: String? = null): String {
        if (mirrorState == "BLOCKED") return "Blocked by lane"
        if (removalReason == "DECAYED" || mirrorState == "DECAYED") return "Decayed"
        when (userAction) {
            "ARCHIVED" -> return "Archived"
            "AUTO_DISMISSED" -> return "Auto-dismissed by rule"
            "OPENED" -> return "Opened"
            "SNOOZED" -> return "Snoozed"
        }
        return when (removalReason) {
            null -> if (userAction == "DISMISSED") "Dismissed" else "Unknown"
            "CLICK" -> "Opened"
            "CANCEL" -> "Dismissed"
            "CANCEL_ALL" -> "Cleared all"
            "APP_CANCEL", "APP_CANCEL_ALL" -> "Withdrawn by app"
            "LISTENER_CANCEL", "LISTENER_CANCEL_ALL" -> "Removed by Doorman"
            "SNOOZED" -> "Snoozed"
            "TIMEOUT" -> "Timed out"
            "GROUP_SUMMARY_CANCELED" -> "Group cleared"
            "CHANNEL_BANNED", "PACKAGE_BANNED" -> "Notifications turned off"
            "PACKAGE_SUSPENDED" -> "App suspended"
            "USER_STOPPED" -> "App stopped"
            "ERROR" -> "Error"
            else -> "Removed"
        }
    }

    fun reasonLabel(row: NotificationEntity): String =
        reasonLabel(row.removalReason, row.userAction, row.mirrorState)

    private val ARCHIVED_ACTIONS = setOf("DISMISSED", "AUTO_DISMISSED", "ARCHIVED")
}
