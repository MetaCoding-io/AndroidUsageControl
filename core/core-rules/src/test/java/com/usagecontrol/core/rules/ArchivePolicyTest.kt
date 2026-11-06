package com.usagecontrol.core.rules

import com.usagecontrol.core.database.entity.NotificationEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchivePolicyTest {

    private fun row(
        title: String? = "Alice",
        text: String? = "Your package has shipped",
        pkg: String = "com.shop",
        app: String = "Shop",
        laneId: Long? = 3,
        userAction: String = "NONE",
        removedAt: Long? = 10L,
        removalReason: String? = "CANCEL",
        mirrorState: String? = null,
    ) = NotificationEntity(
        packageName = pkg, appName = app, title = title, text = text, subText = null, category = null,
        priority = 0, timestamp = 1L, groupKey = null, isOngoing = false, userAction = userAction,
        actionTimestamp = null, ruleIdIfAutoDismissed = null, removalReason = removalReason,
        removedAt = removedAt, laneId = laneId, mirrorState = mirrorState,
    )

    @Test fun emptyFilterMatchesEverything() {
        assertTrue(ArchiveFilter().isEmpty)
        assertTrue(ArchiveFilter().matches(row(title = null, text = null)))
        assertTrue(ArchiveFilter(query = "   ").matches(row()))
    }

    @Test fun queryIsCaseInsensitiveAndAllTermsRequired() {
        assertTrue(ArchiveFilter(query = "PACKAGE shipped").matches(row()))
        assertTrue(ArchiveFilter(query = "alice").matches(row()))
        assertTrue(ArchiveFilter(query = "shop").matches(row()))
        assertFalse(ArchiveFilter(query = "package refund").matches(row()))
        assertFalse(ArchiveFilter(query = "zebra").matches(row(title = null, text = null)))
    }

    @Test fun laneAndPackageFilters() {
        assertTrue(ArchiveFilter(laneIds = setOf(3, 4)).matches(row()))
        assertFalse(ArchiveFilter(laneIds = setOf(4)).matches(row()))
        assertFalse(ArchiveFilter(laneIds = setOf(3)).matches(row(laneId = null)))
        assertTrue(ArchiveFilter(packages = setOf("com.shop")).matches(row()))
        assertFalse(ArchiveFilter(packages = setOf("com.chat")).matches(row()))
        assertFalse(ArchiveFilter(query = "alice", packages = setOf("com.chat")).matches(row()))
    }

    @Test fun isArchived() {
        assertTrue(ArchivePolicy.isArchived(row()))
        assertTrue(ArchivePolicy.isArchived(row(removedAt = null, userAction = "ARCHIVED")))
        assertTrue(ArchivePolicy.isArchived(row(removedAt = null, userAction = "AUTO_DISMISSED")))
        assertFalse(ArchivePolicy.isArchived(row(removedAt = null, userAction = "NONE")))
        assertFalse(ArchivePolicy.isArchived(null, null))
    }

    @Test fun reasonLabels() {
        assertEquals("Blocked by lane", ArchivePolicy.reasonLabel("LISTENER_CANCEL", "NONE", "BLOCKED"))
        assertEquals("Decayed", ArchivePolicy.reasonLabel("DECAYED", "NONE", "DECAYED"))
        assertEquals("Archived", ArchivePolicy.reasonLabel(null, "ARCHIVED"))
        assertEquals("Auto-dismissed by rule", ArchivePolicy.reasonLabel("LISTENER_CANCEL", "AUTO_DISMISSED"))
        assertEquals("Dismissed", ArchivePolicy.reasonLabel("CANCEL", "DISMISSED"))
        assertEquals("Dismissed", ArchivePolicy.reasonLabel(null, "DISMISSED"))
        assertEquals("Opened", ArchivePolicy.reasonLabel("CLICK", "OPENED"))
        assertEquals("Cleared all", ArchivePolicy.reasonLabel("CANCEL_ALL", "DISMISSED"))
        assertEquals("Withdrawn by app", ArchivePolicy.reasonLabel("APP_CANCEL", "NONE"))
        assertEquals("Removed", ArchivePolicy.reasonLabel("OTHER_99", "NONE"))
        assertEquals("Unknown", ArchivePolicy.reasonLabel(null, null))
        assertEquals("Dismissed", ArchivePolicy.reasonLabel(row()))
    }
}
