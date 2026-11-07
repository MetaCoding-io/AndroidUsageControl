package com.usagecontrol.replyprobe

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput

private const val TAG = "ReplyProbe"
private const val CHANNEL_ID = "probe_messages"
private const val KEY_REPLY = "reply_text"
private const val EXTRA_SENDER = "sender"
private const val EXTRA_TEXT = "text"

/** Conversation history per sender, kept for the process lifetime so replies show in the thread. */
private object Threads {
    val messages = mutableMapOf<String, MutableList<Pair<String?, String>>>()
}

/** Posts (or updates) a messaging notification for [sender]; one notification per sender. */
private fun post(context: Context, sender: String, text: String?, fromMe: Boolean) {
    val nm = context.getSystemService(NotificationManager::class.java)
    nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Messages", NotificationManager.IMPORTANCE_HIGH))

    val thread = Threads.messages.getOrPut(sender) { mutableListOf() }
    if (text != null) thread += (if (fromMe) null else sender) to text

    val id = sender.hashCode()
    val me = Person.Builder().setName("Me").build()
    val style = NotificationCompat.MessagingStyle(me)
    val now = System.currentTimeMillis()
    thread.forEach { (who, body) ->
        style.addMessage(body, now, who?.let { Person.Builder().setName(it).setKey(it).build() })
    }

    val replyIntent = PendingIntent.getBroadcast(
        context, id,
        Intent(context, ReplyReceiver::class.java).putExtra(EXTRA_SENDER, sender),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )
    val reply = NotificationCompat.Action.Builder(0, "Reply", replyIntent)
        .addRemoteInput(RemoteInput.Builder(KEY_REPLY).setLabel("Reply to $sender").build())
        .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
        .setAllowGeneratedReplies(true)
        .build()
    val open = PendingIntent.getActivity(
        context, id,
        Intent(context, ProbeActivity::class.java).putExtra(EXTRA_SENDER, sender),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    val notification = NotificationCompat.Builder(context, CHANNEL_ID)
        .setSmallIcon(android.R.drawable.sym_action_chat)
        .setStyle(style)
        .setCategory(NotificationCompat.CATEGORY_MESSAGE)
        .setShortcutId(sender)
        .setContentIntent(open)
        .setAutoCancel(true)
        .addAction(reply)
        .setOnlyAlertOnce(fromMe)
        .build()
    try {
        NotificationManagerCompat.from(context).notify(id, notification)
        Log.i(TAG, "posted sender=$sender id=$id messages=${thread.size} fromMe=$fromMe")
    } catch (e: SecurityException) {
        Log.e(TAG, "post denied: grant POST_NOTIFICATIONS", e)
    }
}

/** adb entry point: posts an incoming message from extra "sender" with body "text". */
class PostReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val sender = intent.getStringExtra(EXTRA_SENDER) ?: "Probe"
        post(context, sender, intent.getStringExtra(EXTRA_TEXT) ?: "Hello from $sender", fromMe = false)
    }
}

/** Receives the RemoteInput reply; logs it (the assertion point) and appends it to the thread. */
class ReplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val sender = intent.getStringExtra(EXTRA_SENDER) ?: "Probe"
        val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_REPLY)?.toString()
        if (text == null) {
            Log.w(TAG, "reply received sender=$sender with no RemoteInput result")
            return
        }
        Log.i(TAG, "REPLY sender=$sender text=$text")
        post(context, sender, text, fromMe = true)
    }
}

/** Content-intent target, so mirror Open can be checked. */
class ProbeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sender = intent.getStringExtra(EXTRA_SENDER)
        Log.i(TAG, "OPEN sender=$sender")
        setContentView(TextView(this).apply {
            text = sender?.let { "Opened conversation with $it" } ?: "Reply Probe"
            textSize = 20f
            setPadding(48, 48, 48, 48)
        })
    }
}
