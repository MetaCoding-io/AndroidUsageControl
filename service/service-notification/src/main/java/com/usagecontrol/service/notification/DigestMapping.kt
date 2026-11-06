package com.usagecontrol.service.notification

import com.usagecontrol.core.database.entity.NotificationEntity
import com.usagecontrol.core.rules.DigestItem
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** Pure daily-digest decisions for [DigestWorker] (R016); JVM-testable without a device. */
object DigestMapping {

    /** Doorman's own digest channel; never captured or mirrored. */
    const val CHANNEL_ID = "doorman_digest"

    /** Fixed id: each day's digest replaces the previous one. */
    const val NOTIFICATION_ID = 0x5D00_0001

    /** Local time the digest is posted. */
    val DIGEST_TIME: LocalTime = LocalTime.of(20, 0)

    const val WINDOW_MS = 24L * 60 * 60 * 1000

    fun isOwnDigestPost(packageName: String, channelId: String?, ownPackage: String): Boolean =
        packageName == ownPackage && channelId == CHANNEL_ID

    /** Millis from [now] until the next [at] local time in [zone]; a full day when [now] is exactly [at]. */
    fun delayUntilNext(now: Long, zone: ZoneId, at: LocalTime = DIGEST_TIME): Long {
        val current = Instant.ofEpochMilli(now).atZone(zone)
        var next: ZonedDateTime = current.toLocalDate().atTime(at).atZone(zone)
        if (!next.isAfter(current)) next = current.toLocalDate().plusDays(1).atTime(at).atZone(zone)
        return next.toInstant().toEpochMilli() - now
    }

    fun toItem(e: NotificationEntity): DigestItem = DigestItem(
        id = e.id,
        packageName = e.packageName,
        appName = e.appName,
        title = e.title,
        text = e.text,
        laneId = e.laneId,
        mirrorState = e.mirrorState,
        timestamp = e.timestamp,
    )
}
