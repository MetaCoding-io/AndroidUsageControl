package com.usagecontrol.core.rules

import com.usagecontrol.core.database.entity.NotificationEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchiveExportTest {

    private fun row(
        id: Long = 7,
        title: String? = "Alice",
        text: String? = "Your package has shipped",
        laneId: Long? = 3,
    ) = NotificationEntity(
        id = id, packageName = "com.shop", appName = "Shop", title = title, text = text, subText = null,
        category = null, priority = 0, timestamp = 1L, groupKey = null, isOngoing = false, userAction = "NONE",
        actionTimestamp = null, ruleIdIfAutoDismissed = null, removalReason = "CANCEL", removedAt = 10L,
        laneId = laneId, smallIconPath = "icons/com.shop/abc.png", largeIconPath = "icons/com.shop/def.png",
        actionsJson = "[{\"title\":\"Reply\"}]", key = "0|com.shop|1|null|10001",
    )

    private fun str(value: String) = StringBuilder().also { ArchiveExport.appendString(it, value) }.toString()

    @Test fun emptyExportIsAValidEmptyDocument() {
        val json = ArchiveExport.toJson(emptyList(), emptyMap(), exportedAt = 5L)
        assertTrue(json.contains("\"count\": 0"))
        assertTrue(json.contains("\"items\": []"))
        assertTrue(json.contains("\"exportedAt\": 5"))
    }

    @Test fun rowFieldsLaneNameAndReasonAreWritten() {
        val json = ArchiveExport.toJson(listOf(row()), mapOf(3L to "Quiet"), exportedAt = 5L)
        assertTrue(json.contains("\"count\": 1"))
        assertTrue(json.contains("\"id\": 7"))
        assertTrue(json.contains("\"title\": \"Alice\""))
        assertTrue(json.contains("\"lane\": \"Quiet\""))
        assertTrue(json.contains("\"removedAt\": 10"))
        assertTrue(json.contains("\"reason\": ${str(ArchivePolicy.reasonLabel(row()))}"))
    }

    @Test fun iconsActionsAndKeysAreNeverExported() {
        val json = ArchiveExport.toJson(listOf(row()), emptyMap(), exportedAt = 5L)
        assertFalse(json.contains("icons/"))
        assertFalse(json.contains("IconPath"))
        assertFalse(json.contains("Reply"))
        assertFalse(json.contains("10001"))
    }

    @Test fun nullsAndUnknownLanesBecomeJsonNull() {
        val json = ArchiveExport.toJson(listOf(row(title = null, laneId = 99)), emptyMap(), exportedAt = 5L)
        assertTrue(json.contains("\"title\": null"))
        assertTrue(json.contains("\"laneId\": 99"))
        assertTrue(json.contains("\"lane\": null"))
    }

    @Test fun hostileTextIsEscaped() {
        assertEquals("\"a\\\"b\\\\c\\nd\\te\\u0001\\u2028\"", str("a\"b\\c\nd\te\u0001\u2028"))
        val json = ArchiveExport.toJson(listOf(row(text = "say \"hi\"\n}]")), emptyMap(), exportedAt = 5L)
        assertTrue(json.contains("\"text\": \"say \\\"hi\\\"\\n}]\""))
        // Unescaped quotes would break the document; every quote outside escapes is balanced.
        assertEquals(0, json.replace("\\\\", "").replace("\\\"", "").count { it == '"' } % 2)
    }

    @Test fun rowsKeepCallerOrderAndAreCommaSeparated() {
        val json = ArchiveExport.toJson(listOf(row(id = 2), row(id = 1)), emptyMap(), exportedAt = 5L)
        assertTrue(json.indexOf("\"id\": 2") < json.indexOf("\"id\": 1"))
        assertTrue(json.contains("},\n    {"))
        assertTrue(json.contains("\"count\": 2"))
    }
}
