package com.usagecontrol.feature.notifications.archive

import com.usagecontrol.core.common.MirrorActions.RestoreResult
import com.usagecontrol.core.rules.ArchiveFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchiveLogicTest {

    @Test
    fun sqlTerm_isNullForBlankQuery() {
        assertNull(sqlTerm(ArchiveFilter("")))
        assertNull(sqlTerm(ArchiveFilter("   \t ")))
    }

    @Test
    fun sqlTerm_picksLongestLowercasedTerm() {
        assertEquals("invoice", sqlTerm(ArchiveFilter("Bob  INVOICE due")))
    }

    @Test
    fun sqlTerm_stripsLikeWildcards() {
        assertEquals("50off", sqlTerm(ArchiveFilter("50%off")))
        assertNull(sqlTerm(ArchiveFilter("%%")))
        assertNull(escapeLike("_"))
    }

    @Test
    fun toggle_addsAndRemoves() {
        val s = emptySet<Long>().toggle(3).toggle(5)
        assertEquals(setOf(3L, 5L), s)
        assertEquals(setOf(5L), s.toggle(3))
    }

    @Test
    fun retainVisible_dropsHiddenSelections() {
        assertEquals(setOf(2L), setOf(1L, 2L, 9L).retainVisible(listOf(2L, 3L)))
        assertTrue(setOf(1L).retainVisible(emptyList()).isEmpty())
    }

    @Test
    fun tally_countsEachResult() {
        val t = listOf(RestoreResult.RESTORED, RestoreResult.NOT_FOUND, RestoreResult.NO_LANE, RestoreResult.FAILED)
            .fold(RestoreTally()) { acc, r -> acc + r }
        assertEquals(RestoreTally(restored = 1, missing = 1, failed = 2), t)
        assertEquals(4, t.total)
        assertFalse(t.isError)
        assertEquals("Restored 1 of 4, 2 failed, 1 gone", t.message())
    }

    @Test
    fun tally_messages() {
        assertEquals("Nothing selected", RestoreTally().message())
        assertFalse(RestoreTally().isError)
        assertEquals("Restored to your shade", (RestoreTally() + RestoreResult.RESTORED).message())
        assertEquals("Restored 2 to your shade", RestoreTally(restored = 2).message())
    }

    @Test
    fun tally_allFailedOrMissingIsError() {
        val missing = RestoreTally(missing = 2)
        assertTrue(missing.isError)
        assertEquals("Those notifications are no longer in history", missing.message())
        val failed = RestoreTally(missing = 1, failed = 1)
        assertTrue(failed.isError)
        assertEquals("Couldn't restore; check Doorman's notification permission", failed.message())
    }
}
