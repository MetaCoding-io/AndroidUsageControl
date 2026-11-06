# Mirror device matrix (M008 / S02)

How Doorman mirrors behave per source app when that app is routed into the **Quiet** lane.
A mirror is the Doorman re-post of a cancelled original on channel `doorman_lane_<laneId>`.
**Open** means tapping the mirror body launches the original's cached `contentIntent`.
**Reply** means the proxied RemoteInput action (`MirrorActionReceiver`) delivers text to the original app.

Last run: 2026-11-05, emulator `sdk_gphone64_x86_64`, API 36, Gboard IME, no Google account signed in.

| App | Package | Mirror shown | Open | Reply | Notes |
|-----|---------|--------------|------|-------|-------|
| Google Messages (SMS) | `com.google.android.apps.messaging` | ✅ | ✅ | ✅ | Triggered with `adb emu sms send 5551234 …`. The mirror shows a MessagingStyle conversation with "Mark as read" and a proxied "Reply". Logcat: `reply forwarded row=22 … action=1 chars=17`. `content://sms` shows the sent row (`type=2`, body "Doorman T04 reply"). The mirror updated with remote-input history ("You: Doorman T04 reply"), and no spinner was left behind. Tapping the mirror opened `ConversationListActivity`, and the row was recorded as `removalReason=CLICK`. |
| `cmd notification post` (shell) | `com.android.shell` | ✅ | n/a | n/a | MessagingStyle post (`-S messaging`) was mirrored on `doorman_lane_4` with colour `0xff9b7bff`, and the original was cancelled. The shell has no content intent or launch intent, so the mirror opens nothing; this is logged as `no content intent or launch intent`. The post has no RemoteInput action, so there is nothing to proxy. |
| Gmail | `com.google.android.gm` | pending-human | pending-human | pending-human | Installed, but the emulator has no Google account, so Gmail posts no notifications. Needs a signed-in device. Gmail's Reply action opens compose; it is not RemoteInput, so expect it to be copied as a plain action rather than proxied. |
| WhatsApp | `com.whatsapp` | pending-human | pending-human | pending-human | Not installed on the emulator. |
| Signal | `org.thoughtcrime.securesms` | pending-human | pending-human | pending-human | Not installed on the emulator. |
| Telegram | `org.telegram.messenger` | pending-human | pending-human | pending-human | Not installed on the emulator. |
| Slack | `com.Slack` | pending-human | pending-human | pending-human | Not installed on the emulator. |

## How to reproduce

1. `export ANDROID_HOME=$HOME/Android/Sdk; export PATH=$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH`
2. Route the app into Quiet: insert a `routes` row `('APP', <package>, '', 4, now)`, either through the Screener (`doorman://screener`) or a DB edit. For a DB edit, force-stop `com.usagecontrol` first, pull `usage_control.db` together with its `-wal`/`-shm`, then `PRAGMA wal_checkpoint(TRUNCATE)`, push only the `.db`, and delete the on-device `-wal`/`-shm`. Pulling the `.db` alone loses unflushed WAL rows.
3. Trigger a notification and watch `adb logcat -s Mirror` for `decision MIRROR reason=quiet` and `posted mirror id=… channel=doorman_lane_4`.
4. Reply: expand the shade, expand the mirror, tap Reply, then `adb shell input text "…"` and tap Send.
   **Gotcha:** on first focus, Gboard shows a full-screen "Try out your stylus" sheet that swallows injected text. Tap *Cancel* on it first, otherwise the reply field stays empty (this is why T03 could not type a reply).
5. Verify delivery inside the app (for SMS: `adb shell content query --uri content://sms --projection address:body:type`).
6. Remove the test routes afterwards.

## Observations

- Messages' cached content intent lands on the conversation list rather than the specific thread. This is the original app's PendingIntent, used unchanged.
- After the user taps a mirror, the source row keeps `mirrorState=MIRRORED` while `removedAt`/`removalReason=CLICK` are set. The removal fields are authoritative, so nothing reads the stale state today.
