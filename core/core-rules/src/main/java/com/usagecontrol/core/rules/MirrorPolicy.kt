package com.usagecontrol.core.rules

import com.usagecontrol.core.model.Lane
import com.usagecontrol.core.model.LanePolicy
import java.time.LocalTime
import java.time.ZoneId

/** What the capture service should do with a just-posted notification after lane resolution. */
sealed interface MirrorDecision {
    /** A short machine-readable reason, logged under the "Mirror" tag. */
    val reason: String

    /** Leave the original notification untouched (D011: Instant/Live are never touched). */
    data class Pass(override val reason: String) : MirrorDecision

    /** Cancel the original and do not re-post it; history only. */
    data class Block(override val reason: String) : MirrorDecision

    /** Cancel the original and re-post a Doorman mirror on the lane's channel/group. */
    data class Mirror(
        val channelId: String,
        val groupKey: String,
        val silent: Boolean,
        /** Epoch millis at which the mirror should be cancelled; null = never decays. */
        val decayAtMillis: Long?,
        override val reason: String,
    ) : MirrorDecision

    /** Cancel the original and hold it (HELD) until the lane's next batch at [deliverAtMillis]. */
    data class Hold(
        val laneId: Long,
        val deliverAtMillis: Long,
        override val reason: String,
    ) : MirrorDecision
}

/** A parsed breakthrough condition from [Lane.breakthroughsJson]. */
data class Breakthrough(val kind: Kind, val value: String) {
    enum class Kind { PERSON, KEYWORD }
}

/**
 * Pure mirroring decision engine (R014/D011).
 *
 * Rules, in order:
 * 1. Own package -> Pass (loop guard: never re-mirror a Doorman mirror).
 * 2. Ongoing / live notification -> Pass.
 * 3. No lane or Instant lane -> Pass.
 * 4. Breakthrough hit -> Pass (the user explicitly wants it to surface).
 * 5. Blocked -> Block.
 * 6. Batched -> Hold until the next batch time, unless the sender is within its
 *    cooldown ([BatchSchedulePolicy.withinCooldown]), which mirrors silently now.
 * 7. Quiet / Digest -> silent Mirror.
 */
object MirrorPolicy {

    const val CHANNEL_PREFIX = "doorman_lane_"

    fun channelIdFor(laneId: Long): String = "$CHANNEL_PREFIX$laneId"

    fun groupKeyFor(laneId: Long): String = "$CHANNEL_PREFIX$laneId"

    /** postTime + decayMinutes, or null when the lane never decays (decayMinutes <= 0). */
    fun decayAt(postTime: Long, decayMinutes: Int): Long? =
        if (decayMinutes <= 0) null else postTime + decayMinutes * 60_000L

    fun decide(
        lane: Lane?,
        isOngoingOrLive: Boolean,
        isOwnPackage: Boolean,
        breakthroughHit: Boolean,
        postTime: Long,
        batchTimes: List<LocalTime> = emptyList(),
        zone: ZoneId = ZoneId.systemDefault(),
        lastDeliveredForSenderMillis: Long? = null,
        cooldownMinutes: Int = BatchSchedulePolicy.DEFAULT_COOLDOWN_MINUTES,
    ): MirrorDecision {
        if (isOwnPackage) return MirrorDecision.Pass("own-package")
        if (isOngoingOrLive) return MirrorDecision.Pass("ongoing-or-live")
        if (lane == null) return MirrorDecision.Pass("no-lane")
        if (lane.policy == LanePolicy.Instant) return MirrorDecision.Pass("instant")
        if (breakthroughHit) return MirrorDecision.Pass("breakthrough")
        return when (lane.policy) {
            LanePolicy.Blocked -> MirrorDecision.Block("blocked")
            LanePolicy.Batched ->
                if (BatchSchedulePolicy.withinCooldown(lastDeliveredForSenderMillis, postTime, cooldownMinutes)) {
                    silentMirror(lane, postTime, "batched-sender-cooldown")
                } else {
                    MirrorDecision.Hold(
                        laneId = lane.id,
                        deliverAtMillis = BatchSchedulePolicy.nextBatchAtMillis(batchTimes, postTime, zone),
                        reason = "batched",
                    )
                }
            LanePolicy.Quiet, LanePolicy.Digest -> silentMirror(lane, postTime, lane.policy.name.lowercase())
            LanePolicy.Instant -> MirrorDecision.Pass("instant")
        }
    }

    private fun silentMirror(lane: Lane, postTime: Long, reason: String) = MirrorDecision.Mirror(
        channelId = channelIdFor(lane.id),
        groupKey = groupKeyFor(lane.id),
        silent = true,
        decayAtMillis = decayAt(postTime, lane.decayMinutes),
        reason = reason,
    )

    /**
     * True when any breakthrough in [breakthroughsJson] matches. PERSON matches the
     * sender title or [personKey] exactly (case-insensitive); KEYWORD matches a
     * case-insensitive substring of title or text.
     */
    fun breakthroughHit(
        breakthroughsJson: String?,
        title: String?,
        text: String?,
        personKey: String? = null,
    ): Boolean {
        val conditions = parseBreakthroughs(breakthroughsJson)
        if (conditions.isEmpty()) return false
        return conditions.any { c ->
            when (c.kind) {
                Breakthrough.Kind.PERSON ->
                    title.equals(c.value, ignoreCase = true) || personKey.equals(c.value, ignoreCase = true)
                Breakthrough.Kind.KEYWORD ->
                    title?.contains(c.value, ignoreCase = true) == true ||
                        text?.contains(c.value, ignoreCase = true) == true
            }
        }
    }

    /**
     * Minimal JSON parsing (core-rules has no JSON dependency and org.json is not
     * available on the JVM test classpath). Accepts an array whose elements are:
     * - a bare string -> KEYWORD
     * - {"person": "Alice"} / {"keyword": "urgent"}
     * - {"type": "person"|"keyword", "value": "..."}
     * Malformed input yields an empty list (no breakthroughs) rather than throwing.
     */
    fun parseBreakthroughs(json: String?): List<Breakthrough> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            JsonLite(json).parseArray()
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }

    private class JsonLite(private val s: String) {
        private var i = 0

        fun parseArray(): List<Breakthrough> {
            skipWs()
            expect('[')
            val out = ArrayList<Breakthrough>()
            skipWs()
            if (peek() == ']') { i++; return finish(out) }
            while (true) {
                skipWs()
                when (peek()) {
                    '"' -> readString().takeIf { it.isNotBlank() }
                        ?.let { out += Breakthrough(Breakthrough.Kind.KEYWORD, it.trim()) }
                    '{' -> readObject()?.let { out += it }
                    else -> fail()
                }
                skipWs()
                when (next()) {
                    ',' -> continue
                    ']' -> return finish(out)
                    else -> fail()
                }
            }
        }

        private fun finish(out: List<Breakthrough>): List<Breakthrough> {
            skipWs()
            if (i != s.length) fail()
            return out
        }

        private fun readObject(): Breakthrough? {
            expect('{')
            val fields = HashMap<String, String>()
            skipWs()
            if (peek() == '}') { i++; return null }
            while (true) {
                skipWs()
                val key = readString()
                skipWs()
                expect(':')
                skipWs()
                if (peek() == '"') fields[key.lowercase()] = readString() else skipScalar()
                skipWs()
                when (next()) {
                    ',' -> continue
                    '}' -> break
                    else -> fail()
                }
            }
            val typed = fields["type"]?.lowercase()
            val (kind, value) = when {
                typed == "person" -> Breakthrough.Kind.PERSON to fields["value"]
                typed == "keyword" -> Breakthrough.Kind.KEYWORD to fields["value"]
                fields["person"] != null -> Breakthrough.Kind.PERSON to fields["person"]
                fields["keyword"] != null -> Breakthrough.Kind.KEYWORD to fields["keyword"]
                else -> return null
            }
            return value?.trim()?.takeIf { it.isNotEmpty() }?.let { Breakthrough(kind, it) }
        }

        /** Skips a non-string scalar (number/true/false/null); nested containers are rejected. */
        private fun skipScalar() {
            val start = i
            while (i < s.length && s[i] !in ",}] \t\r\n") i++
            if (i == start) fail()
        }

        private fun readString(): String {
            expect('"')
            val sb = StringBuilder()
            while (true) {
                val c = next()
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> when (val e = next()) {
                        '"', '\\', '/' -> sb.append(e)
                        'n' -> sb.append('\n')
                        't' -> sb.append('\t')
                        'r' -> sb.append('\r')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'u' -> {
                            if (i + 4 > s.length) fail()
                            val code = s.substring(i, i + 4).toIntOrNull(16) ?: fail()
                            sb.append(code.toChar())
                            i += 4
                        }
                        else -> fail()
                    }
                    else -> sb.append(c)
                }
            }
        }

        private fun skipWs() { while (i < s.length && s[i].isWhitespace()) i++ }
        private fun peek(): Char = if (i < s.length) s[i] else fail()
        private fun next(): Char = if (i < s.length) s[i++] else fail()
        private fun expect(c: Char) { if (next() != c) fail() }
        private fun fail(): Nothing = throw IllegalArgumentException("malformed breakthroughs json at $i")
    }
}
