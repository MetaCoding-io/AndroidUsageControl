package com.usagecontrol.core.common

import android.net.Uri

/**
 * Deep link from a batch summary's Open action (S03): `doorman://batch/<laneId>`. Handled
 * by MainActivity, which opens that lane's held notifications.
 */
object BatchLink {
    const val SCHEME = "doorman"
    const val HOST = "batch"

    fun matches(uri: Uri?): Boolean = uri?.scheme == SCHEME && uri.host == HOST

    /** Lane id from a batch link; null for anything else. */
    fun laneId(uri: Uri?): Long? =
        uri?.takeIf(::matches)?.pathSegments?.firstOrNull()?.toLongOrNull()?.takeIf { it > 0 }
}
