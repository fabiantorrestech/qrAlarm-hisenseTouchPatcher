# Hardware test plan: phone + Touch Lite + home server

For a Claude Code session running on the user's own computer, with both devices connected over adb. It picks up from the cloud session that built the sync work (branch `main`).

## Context in one paragraph

- **Builds:** this fork builds two APKs. The **eink** flavor (`com.sweak.qralarm.eink`) is for the Hisense Touch Lite (Touch OS 1.0, Android 11, no camera). The **phone** flavor (`com.sweak.qralarm.sync`) is for the user's phone. QRAlarm Pro stays installed but is closed source and isn't part of sync.
- **How sync works:** stopping or snoozing a ring on one device stops or snoozes the same ring on the other. Messages go through the home server (`server/`, Go, long poll) or signed BLE adverts. Linked alarms share their time, days and settings.
- **Safety rule:** a sync message only stops or snoozes a ring already happening for the same linked alarm, started within 3 min. A failure means the alarm rings.
- **Code locations:** `app/src/main/java/com/sweak/qralarm/sync/`, `.../eink/`, `server/`.

## Setup

```sh
# APKs + server binaries: latest green "Build APK" run on main
gh run list --branch main --limit 3
gh run download <run-id> -n QRAlarm-apks -D apks
gh run download <run-id> -n qralarm-sync-server -D server-bin
adb devices -l                      # note both serials
export PHONE=<serial> TOUCH=<serial>
adb -s $TOUCH install -r apks/QRAlarm-EInk-*.apk
adb -s $PHONE install -r apks/QRAlarm-Phone-*.apk
./server-bin/qralarm-sync-server-<os> -data qralarm-sync.json   # note the LAN URL it prints
```

Before upgrading the Touch, back up its existing alarms with **Menu → Backup** in the app.

## Logs to watch (keep running in a second terminal)

```sh
adb -s $TOUCH logcat -v time | grep -iE "qralarm|AlarmService|sync|Bluetooth|AndroidRuntime"
adb -s $PHONE logcat -v time | grep -iE "qralarm|AlarmService|sync|Bluetooth|AndroidRuntime"
adb -s $TOUCH shell dumpsys alarm | grep -A3 com.sweak.qralarm.eink   # alarm registered?
```

## Checklist (record pass / fail plus logcat for every failure)

1. **Upgrade:**
   - Alarms on the Touch survive the update (database v11).
   - Beacon ticked, earbuds unticked.
2. **Pairing:**
   - Touch: Device setup → Sync → server URL → Create pairing code.
   - Phone camera app scans the QR → the app opens with a "Paired" toast.
   - Both show "✓ Server …".
3. **Camera prompt:** first launch asks "Does this device have a camera?". Touch: No (suggested). Phone: Yes.
   - Phone editor shows **Require code to stop** with QR code / Code sheet / Either one. Touch shows **Require code sheet to stop**.
   - Generate a code sheet on the Touch, then Sync now on the phone: the phone's Device setup shows the same sheet number.
   - Turn **Require code** off on the phone: the Touch alarm keeps it on after sync.
4. **Alarm link:** create a 7:00 weekday alarm on the phone. Within about 15 s it appears on the Touch. Editing it on either device changes both.
5. **Stop with the server:**
   - Set a linked alarm 2 min out and lock both devices.
   - Dismiss it on the phone (QR). The Touch stops in under 1 s and its alarm screen closes.
   - Repeat the other way round, using the code sheet on the Touch.
6. **Snooze sync:** snoozing on one snoozes the other, and both ring again at the same time.
7. **Bluetooth only:**
   - Stop the server, or turn Wi-Fi off on both devices. Repeat test 4.
   - The other device should stop in 1–5 s.
   - The Touch may not support sending Bluetooth adverts: the Sync card shows "✗ Bluetooth sending". If so, only Phone → Touch works without the server.
8. **Failure test:** with the server off and Bluetooth off, both alarms still ring and each stops only on its own device.
9. **Chain:** an alarm with 2 follow-ups at 3 min, stopped on the phone. Both devices ring again at +3 min and stop together, twice.
10. **Hands-free (Touch):**
   - Tap Stop to open the code screen, then plug in earbuds or touch the beacon. The alarm stops and the screen closes.
   - Then the same test after tapping Back.
11. **Do not leave / power-off guard:** Home while ringing brings the alarm back. After stopping, it must NOT come back.
12. **Watchdog:**
    - Force-stop the app on the Touch (`adb -s $TOUCH shell am force-stop com.sweak.qralarm.eink`) before a linked alarm.
    - Within about 90 s of the alarm time, the server beeps and its status page shows the warning.
    - Reopen the app afterwards: a force-stop cancels its alarms until it's opened.
13. **Reboot:** reboot the Touch with an alarm set 5 min out. It still rings and still syncs.
14. **Pro import:** export from QRAlarm Pro (Menu → Backup) and import into the phone build. Do all alarms appear?

Fix anything that breaks on a branch, push, wait for CI, and re-run that check.
