package com.usagecontrol.service.notification

import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.IntentCompat
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * Forwards a reply typed into a Doorman mirror to the original app: rebuilds the
 * original RemoteInput result keys, fills the original action PendingIntent via
 * [RemoteInput.addResultsToIntent] and sends it, then updates the mirror so the reply
 * spinner stops. The original PendingIntent travels in the mirror's own intent extras
 * (so a process restart does not lose it), with [PendingIntentCache] as a fallback.
 * Dependencies come from a Hilt entry point so the receiver needs no Hilt_ superclass.
 */
class MirrorActionReceiver : BroadcastReceiver() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface ReceiverEntryPoint {
        fun mirrorPoster(): MirrorPoster
        fun pendingIntentCache(): PendingIntentCache
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_REPLY) return
        val sourceKey = intent.getStringExtra(EXTRA_SOURCE_KEY)
        val rowId = intent.getLongExtra(EXTRA_ROW_ID, -1L)
        val mirrorId = intent.getIntExtra(EXTRA_MIRROR_ID, 0)
        val actionIndex = intent.getIntExtra(EXTRA_ACTION_INDEX, -1)
        val resultKeys = intent.getStringArrayExtra(EXTRA_RESULT_KEYS).orEmpty().filter { it.isNotEmpty() }
        val deps = EntryPointAccessors.fromApplication(context.applicationContext, ReceiverEntryPoint::class.java)
        val poster = deps.mirrorPoster()

        val results = RemoteInput.getResultsFromIntent(intent)
        if (sourceKey.isNullOrEmpty() || mirrorId == 0 || resultKeys.isEmpty() || results == null) {
            Log.w(
                TAG,
                "reply ignored: malformed intent key=$sourceKey mirror=$mirrorId keys=$resultKeys " +
                    "hasResults=${results != null}",
            )
            if (mirrorId != 0) poster.markReplied(mirrorId, null)
            return
        }

        val target = IntentCompat.getParcelableExtra(intent, EXTRA_TARGET, PendingIntent::class.java)
            ?: deps.pendingIntentCache().actionIntent(sourceKey, actionIndex)
        if (target == null) {
            Log.w(TAG, "reply forward failed row=$rowId mirror=$mirrorId: original reply PendingIntent unavailable")
            poster.markReplied(mirrorId, null)
            return
        }

        val inputs = resultKeys.map { RemoteInput.Builder(it).build() }.toTypedArray()
        val fillIn = Intent()
        RemoteInput.addResultsToIntent(inputs, fillIn, results)
        RemoteInput.setResultsSource(fillIn, RemoteInput.getResultsSource(intent))
        val replyText = resultKeys.firstNotNullOfOrNull { results.getCharSequence(it) }

        try {
            target.send(context, 0, fillIn)
            Log.i(TAG, "reply forwarded row=$rowId mirror=$mirrorId action=$actionIndex chars=${replyText?.length ?: 0}")
            poster.markReplied(mirrorId, replyText)
        } catch (e: PendingIntent.CanceledException) {
            Log.w(TAG, "reply forward failed row=$rowId mirror=$mirrorId: original PendingIntent cancelled", e)
            poster.markReplied(mirrorId, null)
        }
    }

    companion object {
        private const val TAG = "Mirror"
        const val ACTION_REPLY = "com.usagecontrol.action.MIRROR_REPLY"
        const val EXTRA_SOURCE_KEY = "sourceKey"
        const val EXTRA_ROW_ID = "rowId"
        const val EXTRA_MIRROR_ID = "mirrorId"
        const val EXTRA_ACTION_INDEX = "actionIndex"
        const val EXTRA_RESULT_KEYS = "resultKeys"
        const val EXTRA_TARGET = "target"

        fun replyIntent(
            context: Context,
            sourceKey: String,
            rowId: Long,
            mirrorId: Int,
            actionIndex: Int,
            resultKeys: List<String>,
            target: PendingIntent,
        ): Intent = Intent(context, MirrorActionReceiver::class.java)
            .setAction(ACTION_REPLY)
            .putExtra(EXTRA_SOURCE_KEY, sourceKey)
            .putExtra(EXTRA_ROW_ID, rowId)
            .putExtra(EXTRA_MIRROR_ID, mirrorId)
            .putExtra(EXTRA_ACTION_INDEX, actionIndex)
            .putExtra(EXTRA_RESULT_KEYS, resultKeys.toTypedArray())
            .putExtra(EXTRA_TARGET, target)
    }
}
