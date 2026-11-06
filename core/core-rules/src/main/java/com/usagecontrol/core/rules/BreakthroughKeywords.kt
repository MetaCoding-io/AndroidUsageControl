package com.usagecontrol.core.rules

/**
 * Edits a lane's breakthroughsJson (format parsed by [MirrorPolicy.parseBreakthroughs]).
 * Output is always re-serialized canonically: keywords as bare strings, people as
 * {"type":"person","value":...}. Malformed input is treated as empty.
 */
object BreakthroughKeywords {

    /** True when [keyword] (case-insensitive, trimmed) is already a KEYWORD breakthrough. */
    fun contains(breakthroughsJson: String?, keyword: String): Boolean {
        val k = keyword.trim()
        return MirrorPolicy.parseBreakthroughs(breakthroughsJson)
            .any { it.kind == Breakthrough.Kind.KEYWORD && it.value.equals(k, ignoreCase = true) }
    }

    /** Adds [keyword] idempotently; returns the input unchanged when blank or already present. */
    fun add(breakthroughsJson: String?, keyword: String): String {
        val k = keyword.trim()
        if (k.isEmpty() || contains(breakthroughsJson, k)) return breakthroughsJson ?: "[]"
        return serialize(MirrorPolicy.parseBreakthroughs(breakthroughsJson) + Breakthrough(Breakthrough.Kind.KEYWORD, k))
    }

    fun remove(breakthroughsJson: String?, keyword: String): String {
        val k = keyword.trim()
        if (!contains(breakthroughsJson, k)) return breakthroughsJson ?: "[]"
        return serialize(
            MirrorPolicy.parseBreakthroughs(breakthroughsJson)
                .filterNot { it.kind == Breakthrough.Kind.KEYWORD && it.value.equals(k, ignoreCase = true) },
        )
    }

    fun serialize(items: List<Breakthrough>): String = items.joinToString(",", "[", "]") {
        when (it.kind) {
            Breakthrough.Kind.KEYWORD -> quote(it.value)
            Breakthrough.Kind.PERSON -> "{\"type\":\"person\",\"value\":${quote(it.value)}}"
        }
    }

    private fun quote(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) {
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c < ' ' -> sb.append("\\u%04x".format(c.code))
                else -> sb.append(c)
            }
        }
        return sb.append('"').toString()
    }
}
