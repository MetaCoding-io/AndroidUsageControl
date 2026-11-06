package com.usagecontrol.core.common

import android.net.Uri

/**
 * Deep link that opens the Archive (R016). Posted by the daily digest's content intent;
 * handled by MainActivity's `doorman://archive` intent filter.
 */
object ArchiveLink {
    const val SCHEME = "doorman"
    const val HOST = "archive"

    const val URI_STRING = "$SCHEME://$HOST"

    fun uri(): Uri = Uri.parse(URI_STRING)

    fun matches(uri: Uri?): Boolean = uri?.scheme == SCHEME && uri.host == HOST
}
