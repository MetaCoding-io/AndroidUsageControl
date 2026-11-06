package com.usagecontrol.feature.notifications.archive

import com.usagecontrol.core.model.Lane
import com.usagecontrol.core.model.LanePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeywordLogicTest {

    private fun lane(id: Long, json: String) =
        Lane(id = id, name = "L$id", colorArgb = 0, policy = LanePolicy.Quiet, decayMinutes = 0, breakthroughsJson = json)

    @Test
    fun rowKeywords_takesFirstDistinctKeywords() {
        assertEquals(listOf("invoice", "overdue", "acme"), rowKeywords("Invoice overdue", "Invoice from ACME, pay soon"))
    }

    @Test
    fun rowKeywords_emptyForNoTextOrZeroN() {
        assertEquals(emptyList<String>(), rowKeywords(null, null))
        assertEquals(emptyList<String>(), rowKeywords("the and", "to of"))
        assertEquals(emptyList<String>(), rowKeywords("Invoice", "overdue", n = 0))
    }

    @Test
    fun pageKeyword_normalizesOrRejects() {
        assertEquals("invoice", pageKeyword("  Invoice! "))
        assertNull(pageKeyword(null))
        assertNull(pageKeyword(""))
        assertNull(pageKeyword("the"))
        assertNull(pageKeyword("12345"))
        assertNull(pageKeyword("ab"))
    }

    @Test
    fun mentionsKeyword_isWholeTokenNotSubstring() {
        assertTrue(mentionsKeyword("Your invoice", null, "invoice"))
        assertTrue(mentionsKeyword(null, "INVOICE: due", "invoice"))
        assertFalse(mentionsKeyword("Invoices attached", null, "invoice"))
        assertFalse(mentionsKeyword(null, null, "invoice"))
    }

    @Test
    fun keywordSqlTerm_survivesLikeWildcards() {
        assertEquals("invoice", keywordSqlTerm("invoice"))
        assertEquals("build", keywordSqlTerm("build_42"))
        assertEquals("abc", keywordSqlTerm("abc%de"))
    }

    @Test
    fun laneBreakthroughs_flagsLanesThatAlreadyHaveKeyword() {
        val lanes = listOf(lane(1, "[\"Invoice\"]"), lane(2, "[]"), lane(3, "not json"))
        val result = laneBreakthroughs(lanes, "invoice")
        assertEquals(listOf(true, false, false), result.map { it.hasKeyword })
        assertEquals(listOf(1L, 2L, 3L), result.map { it.lane.id })
    }
}
