package com.usagecontrol.feature.notifications.archive

import com.usagecontrol.core.common.MirrorActions.RestoreResult
import com.usagecontrol.core.rules.ArchiveFilter

/**
 * The single term pushed down to the archiveFlow LIKE: the longest one, as it narrows the most.
 * Null when the filter has no terms. ArchiveFilter re-checks every term in memory.
 */
internal fun sqlTerm(filter: ArchiveFilter): String? =
    filter.terms.maxByOrNull { it.length }?.let(::escapeLike)

/** LIKE has no ESCAPE clause in the query, so drop wildcards rather than letting them match. */
internal fun escapeLike(term: String): String? =
    term.replace("%", "").replace("_", "").takeIf { it.isNotEmpty() }

/** Toggle [id] in a multi-select set. */
internal fun Set<Long>.toggle(id: Long): Set<Long> = if (id in this) this - id else this + id

/** Keep only selected ids still present in [visible], so a filtered-out row is never restored. */
internal fun Set<Long>.retainVisible(visible: Collection<Long>): Set<Long> {
    val keep = visible.toHashSet()
    return filterTo(LinkedHashSet()) { it in keep }
}

/** Tally of a batch restore; [failed] counts NO_LANE and FAILED, [missing] NOT_FOUND. */
data class RestoreTally(val restored: Int = 0, val missing: Int = 0, val failed: Int = 0) {
    val total: Int get() = restored + missing + failed

    operator fun plus(result: RestoreResult): RestoreTally = when (result) {
        RestoreResult.RESTORED -> copy(restored = restored + 1)
        RestoreResult.NOT_FOUND -> copy(missing = missing + 1)
        RestoreResult.NO_LANE, RestoreResult.FAILED -> copy(failed = failed + 1)
    }

    /** Snackbar text; error when nothing was restored. */
    fun message(): String = when {
        total == 0 -> "Nothing selected"
        restored == total -> if (restored == 1) "Restored to your shade" else "Restored $restored to your shade"
        restored == 0 && missing == total -> "Those notifications are no longer in history"
        restored == 0 -> "Couldn't restore; check Doorman's notification permission"
        else -> "Restored $restored of $total" + buildString {
            if (failed > 0) append(", $failed failed")
            if (missing > 0) append(", $missing gone")
        }
    }

    val isError: Boolean get() = total > 0 && restored == 0
}
