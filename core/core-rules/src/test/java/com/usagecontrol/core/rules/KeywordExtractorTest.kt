package com.usagecontrol.core.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeywordExtractorTest {

    @Test fun normalizeStripsPunctuationAndCase() {
        assertEquals("invoice", KeywordExtractor.normalize("Invoice!"))
        assertEquals("o'brien", KeywordExtractor.normalize("'O'Brien'"))
        assertEquals("2fa", KeywordExtractor.normalize("2FA"))
    }

    @Test fun normalizeRejectsStopwordsShortNumericAndBlank() {
        assertNull(KeywordExtractor.normalize("the"))
        assertNull(KeywordExtractor.normalize("ok"))
        assertNull(KeywordExtractor.normalize("12345"))
        assertNull(KeywordExtractor.normalize("..."))
        assertNull(KeywordExtractor.normalize(""))
        assertNull(KeywordExtractor.normalize("x".repeat(KeywordExtractor.MAX_LENGTH + 1)))
    }

    @Test fun tokenizeHandlesNullsAndSeparators() {
        assertEquals(emptyList<String>(), KeywordExtractor.tokenize(null, null))
        assertEquals(listOf("flight", "delayed", "gate"), KeywordExtractor.tokenize("Flight delayed:", null, "(gate) 42"))
    }

    @Test fun keywordsOfDedupesWithinDocument() {
        assertEquals(listOf("invoice", "due"), KeywordExtractor.keywordsOf("Invoice due", "invoice INVOICE due"))
    }

    @Test fun topKeywordsCountsPerDocumentAndIsStable() {
        val docs = listOf(
            "Invoice due" to "Invoice #1 is due",
            "Invoice paid" to null,
            "Standup" to "standup moved, invoice",
            null to null,
        )
        val top = KeywordExtractor.topKeywords(docs, 3)
        assertEquals(KeywordCount("invoice", 3), top[0])
        // ties broken alphabetically
        assertEquals(listOf("due", "moved"), top.drop(1).map { it.keyword })
        assertEquals(top, KeywordExtractor.topKeywords(docs.reversed(), 3))
    }

    @Test fun topKeywordsBoundaries() {
        assertTrue(KeywordExtractor.topKeywords(emptyList(), 5).isEmpty())
        assertTrue(KeywordExtractor.topKeywords(listOf("Invoice" to null), 0).isEmpty())
        assertTrue(KeywordExtractor.topKeywords(listOf("Invoice" to null), 5, minCount = 2).isEmpty())
    }
}
