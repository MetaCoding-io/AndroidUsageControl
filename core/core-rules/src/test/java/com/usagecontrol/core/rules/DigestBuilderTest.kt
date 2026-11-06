package com.usagecontrol.core.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DigestBuilderTest {

    private val lanes = mapOf(3L to "Batched", 4L to "Quiet", 6L to "Blocked")

    private fun item(
        id: Long,
        title: String? = "Alice",
        text: String? = "text $id",
        pkg: String = "com.chat",
        app: String = "Chat",
        laneId: Long? = 4,
        state: String? = "MIRRORED",
        ts: Long = id,
    ) = DigestItem(id, pkg, app, title, text, laneId, state, ts)

    @Test fun emptyDay() {
        val d = DigestBuilder.build(emptyList(), lanes)
        assertTrue(d.isEmpty)
        assertEquals(0, d.itemCount)
        assertEquals("Doorman digest: a quiet day", d.title)
        assertEquals(listOf("No notifications in the last 24 hours."), d.lines)
    }

    @Test fun countsPerLaneAppSenderAndTotals() {
        val items = listOf(
            item(1, title = "Alice", text = "Invoice due"),
            item(2, title = "Alice", text = "Invoice paid", laneId = 3, state = "HELD"),
            item(3, title = "Bob", pkg = "com.shop", app = "Shop", text = "Sale", laneId = 6, state = "BLOCKED"),
            item(4, title = null, pkg = "com.shop", app = "", laneId = null, text = "Order shipped"),
        )
        val d = DigestBuilder.build(items, lanes)
        assertFalse(d.isEmpty)
        assertEquals(4, d.itemCount)
        assertEquals("Doorman digest: 4 notifications, 1 waiting", d.title)
        assertEquals(
            listOf(
                "4 notifications (1 held, 1 blocked)",
                "Lanes: Batched 1, Blocked 1, Quiet 1",
                "Top apps: Chat 2, Shop 1, com.shop 1",
                "Top senders: Alice 2, Bob 1",
                "Keywords: invoice",
            ),
            d.lines,
        )
    }

    @Test fun singularAndNoHeldSuffix() {
        val d = DigestBuilder.build(listOf(item(1)), lanes)
        assertEquals("Doorman digest: 1 notification", d.title)
        assertEquals("1 notification", d.lines.first())
    }

    @Test fun dedupesByIdAndByRepostedContent() {
        val items = listOf(item(1, text = "same"), item(1, text = "same"), item(2, text = "same", ts = 5), item(3, text = "other"))
        val d = DigestBuilder.build(items, lanes)
        assertEquals(2, d.itemCount)
        assertEquals(listOf(1L, 3L), DigestBuilder.dedupe(items).map { it.id })
    }

    @Test fun deterministicRegardlessOfInputOrder() {
        val items = (1L..12L).map { item(it, title = "S${it % 4}", text = "Build failed on main $it", laneId = 3 + it % 2) }
        assertEquals(DigestBuilder.build(items, lanes), DigestBuilder.build(items.reversed(), lanes))
    }

    @Test fun unknownLaneIdFallsBackToUnfiled() {
        val d = DigestBuilder.build(listOf(item(1, laneId = 99)), lanes)
        assertTrue(d.lines.contains("Lanes: Unfiled 1"))
    }
}
