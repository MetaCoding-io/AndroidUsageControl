package com.usagecontrol.core.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BreakthroughKeywordsTest {

    @Test fun addToEmptyAndNull() {
        assertEquals("[\"urgent\"]", BreakthroughKeywords.add("[]", "urgent"))
        assertEquals("[\"urgent\"]", BreakthroughKeywords.add(null, " urgent "))
    }

    @Test fun addIsIdempotentCaseInsensitive() {
        val once = BreakthroughKeywords.add("[]", "Urgent")
        assertEquals(once, BreakthroughKeywords.add(once, "urgent"))
        assertTrue(BreakthroughKeywords.contains(once, "URGENT"))
    }

    @Test fun preservesPeopleAndLegacyShapes() {
        val json = "[{\"person\":\"Alice\"},{\"keyword\":\"invoice\"}]"
        val out = BreakthroughKeywords.add(json, "flight")
        assertEquals("[{\"type\":\"person\",\"value\":\"Alice\"},\"invoice\",\"flight\"]", out)
        assertTrue(MirrorPolicy.breakthroughHit(out, "Alice", null))
        assertTrue(MirrorPolicy.breakthroughHit(out, null, "Your flight is boarding"))
        // person "invoice" is not a keyword, so add still appends the keyword
        assertFalse(BreakthroughKeywords.contains("[{\"person\":\"invoice\"}]", "invoice"))
    }

    @Test fun blankKeywordIsNoOp() {
        assertEquals("[\"a b\"]", BreakthroughKeywords.add("[\"a b\"]", "   "))
    }

    @Test fun malformedJsonTreatedAsEmpty() {
        assertEquals("[\"urgent\"]", BreakthroughKeywords.add("{not json", "urgent"))
    }

    @Test fun escapesAndRoundTrips() {
        val out = BreakthroughKeywords.add("[]", "say \"hi\"\\now")
        assertEquals(listOf(Breakthrough(Breakthrough.Kind.KEYWORD, "say \"hi\"\\now")), MirrorPolicy.parseBreakthroughs(out))
    }

    @Test fun removeKeyword() {
        assertEquals("[]", BreakthroughKeywords.remove("[\"urgent\"]", "URGENT"))
        assertEquals("[\"x\"]", BreakthroughKeywords.remove("[\"x\"]", "urgent"))
    }
}
