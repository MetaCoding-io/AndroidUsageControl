# Batch verification (M008 / S03)

End-to-end check of Batched-lane holding and delivery on a real runtime.
A held notification has its original cancelled and its row set to `mirrorState=HELD` with `heldUntil`. One `AlarmManager` alarm per lane fires at the next batch time. A batch summary is posted on channel `doorman_batch_<laneId>` with **Open / Deliver all / Keep holding** actions.

Last run: 2026-11-05 23:43–23:55 EST, emulator `sdk_gphone64_x86_64` (Medium_Phone_API_36.1), API 36, debug build.
Test source: `com.android.shell` routed to the Batched lane (id 3) via an `APP` route. The lane had breakthrough `["URGENT"]` and batch times `["09:00","12:30","18:00","23:49"]`, later `…"23:53"`.

## Results

| # | Check | Result | Evidence |
|---|-------|--------|----------|
| 1 | DB instrumentation tests (`MigrationTest` incl. `migrate6To7`, `NotificationDaoTest` held queries, `RouteDaoTest`) | ✅ pass | `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.package=com.usagecontrol.db`: 44 tests, 0 failures, 0 errors. |
| 2 | Batched-lane post is held, not mirrored | ✅ pass | Posted Alice/Bob/Carol: `Mirror: decision HOLD reason=batched row=19 … lane=3` and `Batch: hold row=19 … deliverAt=1793940540000` (23:49:00). `original … cancelled for mirror null; row stays live`. No `doorman_lane_3` mirror appeared in `dumpsys notification`. |
| 3 | Alarm armed per lane at the batch time | ✅ pass | `Batch: alarm scheduled lane=3 at=1793940540000 exact=true reason=hold`. `dumpsys alarm` showed `RTC_WAKEUP … tag=*walarm*:com.usagecontrol.action.BATCH_ALARM origWhen=2026-11-05 23:49:00.000 exactAllowReason=policy_permission`. |
| 4 | Alarm re-armed after force-stop (alarms wiped) on restart and listener reconnect | ✅ pass | After `am force-stop` and relaunch: `rescheduleAll reason=boot lanes=1 held=3` and `rescheduleAll reason=listener-connected lanes=1 held=3`, each with `alarm scheduled … at=1793940540000`. |
| 5 | Now screen: Next batch card and hero held count | ✅ pass | uiautomator: `interruptions today · 3 held`, `Next batch · Batched`, `23:49`, `3 notifications held`, `Deliver now`. Screenshot: `docs/img/batch-next-card.png`. After Keep holding the card read `Tomorrow 09:00`, `2 notifications held`. |
| 6 | Alarm fires with screen **on** → deferred, bounded by max-delay | ✅ pass | `23:49:00.013 alarm fire lane=3 held=3`, then `deferral lane=3 reason=deferred-awaiting-breakpoint until=1793942340000 (max-delay)` (23:49 + 30 min) and `alarm scheduled … reason=max-delay`. |
| 7 | Screen-off breakpoint delivers a due batch | ✅ pass | `KEYCODE_SLEEP` at 23:49:09: `breakpoint ScreenOff lane=3 deliver=true reason=breakpoint-screen-off`, then `summary posted lane=3 count=3 … nextBatch=1793973600000` (09:00 tomorrow). |
| 8 | Screen-off before the batch is due does not deliver early | ✅ pass | Screen turned off at 23:50 with Dave/Erin held for 23:53: no breakpoint delivery logged (`onBreakpoint` only considers lanes with `heldUntil <= now`). The rows stayed HELD until `23:53:00.010 alarm fire lane=3 held=2`. |
| 9 | Alarm fires with screen already **off** → summary immediately | ✅ pass | `23:53:00.022 summary posted lane=3 count=2 reason=breakpoint-screen-off`. |
| 10 | Summary content and three actions | ✅ pass | `dumpsys notification`: `channel=doorman_batch_3 … color=0xff2ed3e6 actions=3`, `android.title=Batched · 3 held`, `textLines (3)`. Actions: `[0] "Open"` (startActivity), `[1] "Deliver all"` (broadcast), `[2] "Keep holding"` (broadcast). Shade lines: `Shell: Alice — Lunch` and so on. Screenshot: `docs/img/batch-summary.png`. |
| 11 | Deliver all → mirrors appear, rows DELIVERED, summary and alarm cancelled | ✅ pass | `action taken DELIVER_ALL lane=3`. Three `posted mirror … channel=doorman_lane_3 silent=true` (rows 19–21). `action deliver-all lane=3 delivered=3 failed=0 remaining=0`, then `alarm cancelled lane=3 reason=deliver-all:all-delivered`. No `doorman_batch` notification remained. DB: rows 19–21 `mirrorState=DELIVERED`, `heldUntil=NULL`, `deliveredAt=1793940571390`, `mirrorId` set. |
| 12 | Keep holding → reschedule logged, summary cancelled | ✅ pass | `action taken KEEP_HOLDING lane=3`, `alarm scheduled lane=3 at=1793973600000 exact=true reason=keep-holding`, `action keep-holding lane=3 moved=2 nextBatch=1793973600000`. `doorman_batch` count = 0, and `dumpsys alarm` showed `origWhen=2026-11-06 09:00:00.000`. |
| 13 | Breakthrough bypasses holding | ✅ pass | `Frank: "URGENT server down"`: `decision PASS reason=breakthrough row=24`. The original `tag=bt6 channel=shell_cmd` stayed in the shade, with no hold and no mirror. |
| 14 | Sender cooldown bypasses holding | ✅ pass | Alice re-posted 7 min after her batch delivery: `decision MIRROR reason=batched-sender-cooldown row=25`, `deliver now row=25 lane=3 reason=batched-sender-cooldown lastShown=1793940571390`, `posted mirror … channel=doorman_lane_3 silent=true`. |
| 15 | Now card Deliver now | ✅ pass | `posted mirror` for rows 22 and 23, `action deliver-now lane=3 delivered=2 failed=0 remaining=0`, `alarm cancelled … reason=deliver-now:all-delivered`, `action deliver-now lane=3 delivered=2 (from Now)`. The card then read `Nothing held`. |
| 16 | Time-zone change re-points held rows | ✅ pass | `cmd alarm set-timezone America/Los_Angeles`: `held lane=3 re-pointed 1793973600000 -> 1793951580000 (TIMEZONE_CHANGED)`, i.e. the next local batch 23:53 PST, and the alarm was re-armed. Switching back to `America/New_York` re-pointed the row to 09:00 EST (`1793973600000`). |
| 17 | Open action deep link | ⚠️ partial | `am start -d doorman://batch/3` resolves to `com.usagecontrol/.MainActivity` (`Status: ok`). The app has no batch-specific destination, so Open lands on the app's start destination (on this emulator, onboarding Welcome, because onboarding was never completed). |

## How to reproduce

1. `export ANDROID_HOME=$HOME/Android/Sdk; export PATH=$ANDROID_HOME/platform-tools:$PATH`
2. Run the connected DB tests **before** installing for manual checks; AGP uninstalls the app afterwards. Then `./gradlew :app:installDebug`, `pm grant com.usagecontrol android.permission.POST_NOTIFICATIONS`, and `cmd notification allow_listener com.usagecontrol/.service.notification.NotificationCaptureService`.
3. Edit the DB (same procedure as `docs/mirror-device-matrix.md`): force-stop, pull `.db`/`-wal`/`-shm`, then `PRAGMA wal_checkpoint(TRUNCATE)`. Insert `routes('APP','com.android.shell','',3,now)` and set `lanes.batchTimesJson` for id 3 to include a time a few minutes ahead. Push only the `.db` and delete the on-device `-wal`/`-shm`, then relaunch.
4. Post with distinct titles so sender cooldown does not interfere: `adb shell "cmd notification post -t Dave bt4 'Dinner plans'"`. Quote the whole command, otherwise `adb shell` word-splits the text.
5. Watch `adb logcat -s Batch Mirror`. Use `input keyevent KEYCODE_SLEEP` for the screen-off breakpoint, and `cmd statusbar expand-notifications` plus a uiautomator dump to tap the summary actions.
6. Clean up: delete the route and restore `batchTimesJson='["09:00","12:30","18:00"]'` and `breakthroughsJson='[]'` on lane 3. Both were restored after this run.

## Observations

- **Doubled listener binding (test artifact):** toggling `disallow_listener`/`allow_listener` while the system was already rebinding after a force-stop left two `INotificationListener` registrations for the same service. Every callback then ran twice (each `hold row=…` logged twice). The handling was idempotent: same HELD row, same alarm time, one cancelled original. A clean force-stop and relaunch left a single registration and the doubling stopped. Do not toggle the listener right after a force-stop.
- `am broadcast` cannot reach `BatchAlarmReceiver`/`BatchActionReceiver`, because they are non-exported. Alarms were triggered by real batch times a few minutes ahead, and actions by tapping the shade.
- Rows delivered through sender cooldown keep `mirrorState=MIRRORED` with `deliveredAt=NULL`. `lastDeliveredAtForSender` still counts them, through `COALESCE(deliveredAt, timestamp)` over MIRRORED.
- After the run, `screen_off_timeout` on the emulator was set to 60000 ms (it was raised to 30 min during the run).
