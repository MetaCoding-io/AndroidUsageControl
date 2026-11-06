package com.usagecontrol.core.rules

/** One captured notification as seen by the daily digest. */
data class DigestItem(
    val id: Long,
    val packageName: String,
    val appName: String,
    val title: String?,
    val text: String?,
    val laneId: Long?,
    /** MirrorState name (HELD, BLOCKED, ...) or null. */
    val mirrorState: String?,
    val timestamp: Long,
)

data class Digest(
    val title: String,
    val lines: List<String>,
    val itemCount: Int,
    val isEmpty: Boolean,
)

/**
 * Template (on-device, no network) daily digest (R016). Deterministic: equal inputs in
 * any order produce identical output. Items are de-duplicated by [DigestItem.id] and,
 * for re-posted updates, by (package, title, text).
 */
object DigestBuilder {

    const val TOP_N = 3

    fun build(items: List<DigestItem>, laneNames: Map<Long, String>, topN: Int = TOP_N): Digest {
        val unique = dedupe(items)
        if (unique.isEmpty()) {
            return Digest("Doorman digest: a quiet day", listOf("No notifications in the last 24 hours."), 0, true)
        }
        val n = unique.size
        val held = unique.count { it.mirrorState == "HELD" }
        val blocked = unique.count { it.mirrorState == "BLOCKED" }
        val lines = ArrayList<String>()

        lines += "$n ${plural(n, "notification")}" +
            listOfNotNull(
                held.takeIf { it > 0 }?.let { "$it held" },
                blocked.takeIf { it > 0 }?.let { "$it blocked" },
            ).joinToString(", ").let { if (it.isEmpty()) "" else " ($it)" }

        topCounts(unique.groupingBy { laneLabel(it.laneId, laneNames) }.eachCount(), topN)
            .takeIf { it.isNotEmpty() }?.let { lines += "Lanes: ${it.joinToString(", ") { (k, c) -> "$k $c" }}" }

        topCounts(unique.groupingBy { it.appName.ifBlank { it.packageName } }.eachCount(), topN)
            .takeIf { it.isNotEmpty() }?.let { lines += "Top apps: ${it.joinToString(", ") { (k, c) -> "$k $c" }}" }

        topCounts(
            unique.mapNotNull { it.title?.trim()?.takeIf { t -> t.isNotEmpty() } }.groupingBy { it }.eachCount(),
            topN,
        ).takeIf { it.isNotEmpty() }?.let { lines += "Top senders: ${it.joinToString(", ") { (k, c) -> "$k $c" }}" }

        // Body text only: senders already have their own line.
        KeywordExtractor.topKeywords(unique.map { null to it.text }, topN, minCount = 2)
            .takeIf { it.isNotEmpty() }?.let { kws -> lines += "Keywords: ${kws.joinToString(", ") { it.keyword }}" }

        val title = "Doorman digest: $n ${plural(n, "notification")}" + if (held > 0) ", $held waiting" else ""
        return Digest(title, lines, n, false)
    }

    fun dedupe(items: List<DigestItem>): List<DigestItem> =
        items.sortedWith(compareBy<DigestItem> { it.timestamp }.thenBy { it.id })
            .distinctBy { it.id }
            .distinctBy { Triple(it.packageName, it.title?.trim(), it.text?.trim()) }

    private fun laneLabel(laneId: Long?, laneNames: Map<Long, String>): String =
        laneId?.let { laneNames[it] } ?: "Unfiled"

    private fun topCounts(counts: Map<String, Int>, n: Int): List<Pair<String, Int>> =
        counts.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(n)
            .map { it.key to it.value }

    private fun plural(n: Int, word: String) = if (n == 1) word else "${word}s"
}
