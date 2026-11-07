package com.usagecontrol.core.common

import android.net.Uri

/**
 * Deep link that opens the mirror Snooze picker (R015): `doorman://snooze/<rowId>`. Posted
 * as the Snooze action on Doorman mirrors; handled by the app's SnoozeActivity.
 */
object SnoozeLink {
    const val SCHEME = "doorman"
    const val HOST = "snooze"

    fun uri(rowId: Long): Uri = Uri.parse("$SCHEME://$HOST/$rowId")

    fun matches(uri: Uri?): Boolean = uri?.scheme == SCHEME && uri.host == HOST

    /** Row id from a snooze link; null for anything else. */
    fun rowId(uri: Uri?): Long? =
        uri?.takeIf(::matches)?.pathSegments?.firstOrNull()?.toLongOrNull()?.takeIf { it > 0 }
}
