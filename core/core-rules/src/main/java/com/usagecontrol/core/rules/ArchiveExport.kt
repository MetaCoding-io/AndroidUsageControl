package com.usagecontrol.core.rules

import com.usagecontrol.core.database.entity.NotificationEntity

/**
 * JSON export of archived notifications (R016). Text fields only: icon paths, action
 * payloads and anything PendingIntent-derived are never written. Hand-rolled so it runs
 * on the JVM in tests (org.json is stubbed there); every string is escaped per RFC 8259.
 */
object ArchiveExport {

    const val FORMAT_VERSION = 1

    fun toJson(rows: List<NotificationEntity>, laneNames: Map<Long, String>, exportedAt: Long): String {
        val sb = StringBuilder()
        sb.append("{\n")
        sb.append("  \"format\": \"doorman-archive\",\n")
        sb.append("  \"version\": ").append(FORMAT_VERSION).append(",\n")
        sb.append("  \"exportedAt\": ").append(exportedAt).append(",\n")
        sb.append("  \"count\": ").append(rows.size).append(",\n")
        sb.append("  \"items\": [")
        rows.forEachIndexed { index, row ->
            sb.append(if (index == 0) "\n" else ",\n")
            sb.append("    ")
            appendRow(sb, row, laneNames)
        }
        if (rows.isNotEmpty()) sb.append("\n  ")
        sb.append("]\n}\n")
        return sb.toString()
    }

    private fun appendRow(sb: StringBuilder, row: NotificationEntity, laneNames: Map<Long, String>) {
        val fields = listOf<Pair<String, Any?>>(
            "id" to row.id,
            "packageName" to row.packageName,
            "appName" to row.appName,
            "title" to row.title,
            "text" to row.text,
            "subText" to row.subText,
            "category" to row.category,
            "channelId" to row.channelId,
            "isConversation" to row.isConversation,
            "timestamp" to row.timestamp,
            "removedAt" to row.removedAt,
            "removalReason" to row.removalReason,
            "userAction" to row.userAction,
            "reason" to ArchivePolicy.reasonLabel(row),
            "laneId" to row.laneId,
            "lane" to row.laneId?.let { laneNames[it] },
            "mirrorState" to row.mirrorState,
        )
        sb.append('{')
        fields.forEachIndexed { i, (name, value) ->
            if (i > 0) sb.append(", ")
            appendString(sb, name)
            sb.append(": ")
            when (value) {
                null -> sb.append("null")
                is String -> appendString(sb, value)
                is Number, is Boolean -> sb.append(value.toString())
                else -> appendString(sb, value.toString())
            }
        }
        sb.append('}')
    }

    /** Appends [value] as a JSON string literal. */
    fun appendString(sb: StringBuilder, value: String) {
        sb.append('"')
        for (c in value) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (c < ' ' || c == ' ' || c == ' ') {
                    sb.append("\\u").append(String.format("%04x", c.code))
                } else {
                    sb.append(c)
                }
            }
        }
        sb.append('"')
    }
}
