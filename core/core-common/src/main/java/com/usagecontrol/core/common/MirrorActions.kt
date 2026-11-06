package com.usagecontrol.core.common

/**
 * Doorman mirror actions for feature modules (R014). Implemented and bound by
 * service-notification, like [NotificationActions].
 */
interface MirrorActions {

    /** Outcome of [restore]. */
    enum class RestoreResult {
        /** The row was re-posted as a Doorman mirror. */
        RESTORED,

        /** No history row with that id. */
        NOT_FOUND,

        /** No lane can carry a mirror (every lane is Instant or Blocked). */
        NO_LANE,

        /** Doorman could not post (notifications disabled or the post was rejected). */
        FAILED,
    }

    /** Re-posts an archived or dismissed history row as a Doorman mirror (mirrorState RESTORED). */
    suspend fun restore(recordId: Long): RestoreResult
}
