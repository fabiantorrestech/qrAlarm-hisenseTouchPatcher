# QRAlarm E-Ink: fork for the Hisense Touch Lite

This is a fork of [QRAlarm](https://github.com/sweakpl/qralarm-android) (GPL-3.0) for the Hisense Touch Lite. That device has an e-ink screen and no camera, so you can't scan a QR code to stop an alarm. This fork proves you got out of bed in other ways:

| Method | How it stops the alarm | Strength |
|---|---|---|
| **Code sheet** | The alarm asks for the 8-digit code in one random cell (e.g. `C14`) of a printed 4 x 4 in sheet with 80 codes | Strong |
| **BLE beacon** | Hold the device against a Bluetooth tag kept in another room. The threshold is calibrated, and the reading must hold for about 2.5 s | Medium |
| **Headphones** | Plug in wired or USB-C earbuds kept in another room. Bluetooth headphones don't count | Weak |
| **Emergency task** | Upstream's slider game: the last resort | n/a |

The beacon and headphone methods work hands-free: while a code-protected alarm rings, you don't have to tap **Stop** first.

**Camera or not:** on first launch the app asks whether this device has a camera you use to scan QR codes (the e-ink build suggests **No**). Change it later in **Menu → Device setup → This device**.

**Per alarm:**
- **No camera** (Touch Lite): with **Require code sheet to stop** on, tick which extra methods count for that alarm (beacon, earbuds). The code sheet always works. **Generate / print sheet** and **Pair beacon** under those methods open that setup without leaving the alarm; unsaved changes are kept.
- **Camera** (phone): with **Require code to stop** on, pick **QR code**, **Code sheet** or **Either one**. A code-sheet alarm asks for the QR code until this device has a sheet.
- Emergency is set under **Advanced settings**.

**Special settings** (alarm editor → **Special settings**). These are this fork's own versions of the QRAlarm Pro features; Pro itself is closed source:
| Setting | What it does | Needs |
|---|---|---|
| Block volume down | Volume-down and mute are ignored and the volume is put back while it rings | nothing |
| Keep ringer on | Raises the alarm volume to at least 70% and gets through "total silence" Do Not Disturb (Android 14 and older; Android 15+ no longer lets apps change it) | DND access |
| Do not leave alarm | Home or app switching brings the alarm straight back | Accessibility service or "Display over other apps" |
| Power-off guard | Closes the power menu while the alarm rings | Accessibility service |

**Allow all with Shizuku** on that screen grants all of these at once. Power-off guard depends on how Touch OS draws its power menu, so test it once. A hard reset (long-press) can't be blocked.

**Alarms chain** (alarm editor → **Alarms chain**): up to 5 follow-up rings, each 3–30 min after you stop the previous one. Every ring needs the same proof again. The emergency task ends the chain. Each new occurrence of the alarm starts its own chain.

The fork also adds:
- **Shizuku one-tap grants:** notifications, Bluetooth, full-screen alarms, the battery-optimization exemption, background running and the standby bucket.
- **Alarm guard:** a quiet persistent notification plus a health check every 15 minutes. It re-registers alarms the firmware dropped.
- **Ring resume:** if the app is killed while an alarm rings (Hisense cleaner, crash, update), that alarm rings again as soon as the app restarts: within 30 minutes of the first ring, at most 3 times. Stopping, snoozing or dismissing it ends this for good.
- **Silent test carry-over:** a snooze or chain re-ring of a silent test ring (adb silent test mode) is silent too, even after the silent window ends. A real alarm caught inside a silent window therefore stays silent through its snoozes and chain re-rings (for up to 15 h).
- **E-ink theme:** pure black on white. Animations, ripples and screen transitions inside the app are off without Shizuku. For the rest of the system, set the 3 animation scales in Developer options to Off (or use the Shizuku button).
- **Separate app id** (`com.sweak.qralarm.eink`), so it can be installed alongside upstream QRAlarm.

## Two builds: Touch Lite and phone

CI builds two APKs from the same code. Each has its own app id, so both install next to upstream QRAlarm and QRAlarm Pro.

| APK | App id | For |
|---|---|---|
| `QRAlarm-EInk-*.apk` | `com.sweak.qralarm.eink` | Hisense Touch Lite: no camera, e-ink theme, code sheet / beacon / earbuds |
| `QRAlarm-Phone-*.apk` | `com.sweak.qralarm.sync` | Your phone: QR codes with the camera, normal themes |

Both builds have the Pro-style features, the alarm guard, and phone <-> Touch sync.

To move alarms over from QRAlarm Pro, use **Menu → Backup** in Pro to export, then import that file in the phone build. Pro's closed-source code can't take part in sync, so keep your alarms in this app.

## Phone <-> Touch sync

Stop or snooze an alarm on one device and the same ring stops or snoozes on the other. Alarm times, days and settings are shared too. Ringtone, volume, QR codes, **Require code** on/off, the dismiss method (QR / code sheet / either) and the beacon / earbud ticks stay per device ([ADR 2](doc/adr/0002-keep-dismiss-criteria-per-device.md)).

Both devices use **one printed code sheet**. A sheet made on either device is sent to the other, encrypted, through the home server, and replaces the old one there ([ADR 3](doc/adr/0003-share-the-code-sheet-encrypted-through-the-sync-server.md)). Without a home server, each device needs its own sheet.

| Path | Speed | Needs |
|---|---|---|
| Home server (`server/`, any PC or Raspberry Pi) | under 1 s | Both devices on the home Wi-Fi. No internet needed |
| Bluetooth LE | 1–5 s | Devices within Bluetooth range. No network at all |

Without a home server, alarms set to the same minute on both devices count as linked, and only stop and snooze are shared, over Bluetooth ([ADR 4](doc/adr/0004-match-rings-by-alarm-time-when-paired-without-a-server.md)). Set the server address on both devices or on neither.

Safety rules:
- A sync message can only **stop or snooze a ring that is already happening** for the same linked alarm, started within 3 minutes (and nearer to it than to this device's previous ring of that alarm, so a snooze or chain re-ring isn't stopped by the message about the ring before it). It can never prevent, delay or skip a ring.
- If sync fails, both alarms simply ring.
- A silent test ring in a release build (adb silent test mode) is left out of sync both ways, so testing can't stop a real alarm on the other device. The debug twin syncs only with other test builds.
- Messages are signed (HMAC-SHA256) with a key from pairing, so the server and other Bluetooth devices can't forge them.

Set up:
1. Optional: run the home server (see `server/README.md`) and note its address.
2. On the Touch Lite, open **Menu → Device setup → Sync**. Enter the server address and tap **Create pairing code**.
3. On the phone, scan the QR code with the camera app. It opens the app and pairs. Then enter the server address there too and tap **Save & test**.
4. On both devices, tap **Allow Bluetooth for sync**.

The server's status page shows both devices and the next rings. It beeps if a device misses one.

## First-time setup

1. Install the APK, either from GitHub Actions artifacts or Releases.
2. Open **Menu → E-ink device setup**.
3. **Code sheet:**
   1. Tap **Generate code sheet**, then save the PDF.
   2. Send the PDF to a computer and print it at **100% / Actual size**. The square must measure 4 x 4 in.
   3. Cut along the corner marks and keep the sheet in another room.
   4. **Delete the PDF from the Touch Lite.** Don't screenshot or photograph the codes, or you'd only be cheating yourself.
4. **Beacon (optional):**
   1. Allow Bluetooth and location access, and turn Location on (Android hides beacon adverts otherwise).
   2. Hold the Touch Lite flat against the tag and tap **Pair beacon**.
   3. Tap the top entry in the list (the strongest signal) and keep holding for 5 seconds.
   4. Tap **Test** and walk to your bed. It must say "would keep ringing" there.
5. **Headphones (optional):** tick **Plug in wired earbuds** on the alarm and keep the earbuds in another room. Don't leave them plugged in, or the method is off for that alarm.
6. **Keep alarms alive:**
   1. Install and start [Shizuku](https://shizuku.rikka.app/). On Android 11 start it with **Wireless debugging** (Developer options), or once from a computer with adb. Then tap **Grant everything with Shizuku** and allow the prompt.
      The screen shows each step as it runs and "Result: X of Y succeeded". If it fails, tap **Copy diagnostics** and send the text with your bug report.
   2. Optionally tap **Turn off system animations (e-ink)**.
   3. Leave **Alarm guard** on.
   4. On Hisense Touch OS, swiping QRAlarm away in Recents force-stops it and deletes all its alarms until you open the app again — even with Auto-run allowed and the whitelists set. Don't swipe it away.
7. Set a test alarm 2 minutes out, lock the screen and check that it rings and stops with each method.

### Without Shizuku (adb from a computer)

```sh
PKG=com.sweak.qralarm.eink
adb shell dumpsys deviceidle whitelist +$PKG
adb shell cmd appops set $PKG RUN_IN_BACKGROUND allow
adb shell cmd appops set $PKG RUN_ANY_IN_BACKGROUND allow
adb shell am set-standby-bucket $PKG active
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS      # Android 13+
adb shell pm grant $PKG android.permission.BLUETOOTH_SCAN          # Android 12+
adb shell pm grant $PKG android.permission.ACCESS_FINE_LOCATION    # needed for beacon scans
adb shell pm grant $PKG android.permission.ACCESS_COARSE_LOCATION
adb shell cmd notification allow_dnd $PKG                       # Keep ringer on
adb shell appops set $PKG SYSTEM_ALERT_WINDOW allow             # Do not leave alarm
# Power-off guard / Do not leave alarm: turn on "QRAlarm E-Ink guard" in Settings → Accessibility
```

Hisense (Touch OS) only: add the app to Hisense's own whitelists. Each line reads the list, keeps every entry, and appends the app only if it's missing ("Grant everything with Shizuku" runs the same commands). For the debug build use `com.sweak.qralarm.eink.debug`.

```sh
# Freeze whitelist: "pkg1,pkg2," (comma after each entry)
adb shell 'e=com.sweak.qralarm.eink; s=$(settings get global freez_white_list_apps) || exit 1; [ -n "$s" ] || exit 1; case ",$s," in *",$e,"*) ;; *) case "$s" in null) n="$e," ;; *",") n="$s$e," ;; *) n="$s,$e," ;; esac; settings put global freez_white_list_apps "$n" ;; esac'
# Memory-clean whitelists: "pkg1-0;pkg2-0;" (<package>-<user id>;)
adb shell 'e=com.sweak.qralarm.eink-0; for k in memory_clear_white_list memory_clear_white_list_auto_clean memory_clear_white_list_high_power; do s=$(settings get system $k) || continue; [ -n "$s" ] || continue; case ";$s;" in *";$e;"*) ;; *) case "$s" in null) n="$e;" ;; *";") n="$s$e;" ;; *) n="$s;$e;" ;; esac; settings put system $k "$n" ;; esac; done'
```

Hisense Auto-run can't be changed from a shell. Open Hisense's "Self-running management" screen (or `adb shell am start -n com.hmct.mobilesafe.tools.autorun/.AutoRunMainActivity`), find QRAlarm and switch it to "Allowed to autorun". Without it, Hisense won't restart the app after killing it.

Check the results:

```sh
adb shell dumpsys deviceidle whitelist | grep eink
adb shell cmd appops get com.sweak.qralarm.eink
# Hisense only:
adb shell settings get global freez_white_list_apps
adb shell settings get system memory_clear_white_list
adb shell dumpsys package com.sweak.qralarm.eink | grep "User 0:"   # restricted=false = Auto-run allowed
```

## Beacon tips

- Any cheap BLE tag that advertises continuously works: iBeacon, Eddystone, or anything with a fixed Bluetooth address.
- Tags that rotate their address are matched by their iBeacon or Eddystone ID instead, if they advertise one.
- A dead tag battery means the beacon method simply doesn't fire. The code sheet always works, so keep it.
- If the beacon triggers from too far away, re-pair it while pressing the device harder against the tag. If your tag lets you, lower its transmit power.

## Building

GitHub Actions builds an APK on every push (see `.github/workflows/build-apk.yml`). The APK is uploaded as a run artifact, and also attached to a Release when you push a `v*` tag.

The build uses one of two signing modes:
- **Without secrets:** a debug APK, signed with a key that changes on every run, so each build has to be uninstalled before the next one installs.
- **With secrets (recommended):** a stable, signed release APK, so updates install over each other. To set it up:

  ```sh
  keytool -genkeypair -v -keystore release.jks -alias qralarm-eink -keyalg RSA -keysize 4096 -validity 36500
  base64 -w0 release.jks   # copy the output
  ```

  Then add these repository secrets under **Settings → Secrets and variables → Actions**: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` (`qralarm-eink`) and `KEY_PASSWORD`. Keep `release.jks` somewhere safe: losing it means uninstalling to update.

To build locally, create `keystore.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) or export the `SIGNING_*` variables, then run `./gradlew assembleRelease`. Without a key, run `./gradlew assembleDebug`.

## Where the fork's code lives

| Area | Path |
|---|---|
| Fork switches | `app/src/main/java/com/sweak/qralarm/eink/EInkFork.kt` |
| Code sheet generator, layout and PDF/PNG renderer | `app/src/main/java/com/sweak/qralarm/eink/codesheet/` |
| "Enter the code at C14" screen | `app/src/main/java/com/sweak/qralarm/eink/challenge/` |
| Beacon scanning and calibration math | `app/src/main/java/com/sweak/qralarm/eink/beacon/` |
| Headphone plug detection | `app/src/main/java/com/sweak/qralarm/eink/headset/` |
| Hands-free disarm (used by `AlarmActivity`) | `app/src/main/java/com/sweak/qralarm/eink/disarm/` |
| Camera answer, QR / sheet / either routing | `app/src/main/java/com/sweak/qralarm/eink/DeviceProfile.kt`, `.../eink/dismiss/` |
| Shizuku shell service and grants | `app/src/main/java/com/sweak/qralarm/eink/shizuku/` |
| Guard service and health worker | `app/src/main/java/com/sweak/qralarm/eink/guard/` |
| Setup screen | `app/src/main/java/com/sweak/qralarm/eink/setup/` |
| Per-alarm options and editor sections | `app/src/main/java/com/sweak/qralarm/eink/alarm/` |
| Volume floor / ringer keeper | `app/src/main/java/com/sweak/qralarm/eink/ringing/` |
| Power-off guard and do-not-leave | `app/src/main/java/com/sweak/qralarm/eink/accessibility/` |
| Alarms chain | `app/src/main/java/com/sweak/qralarm/eink/chain/` |
| App-wide animation switch-off | `app/src/main/java/com/sweak/qralarm/eink/ui/EInkMotion.kt` |
| Phone <-> Touch sync (protocol, BLE, server client, setup card) | `app/src/main/java/com/sweak/qralarm/sync/` |
| Home sync server (Go) | `server/` |

Upstream files were changed as little as possible: `DeviceProfile` (the first-run camera answer, defaulting to `EInkFork.USES_CAMERA` per build) gates the camera paths, so upstream updates should still merge cleanly. Design decisions are recorded in `doc/adr/`.

## License

GPL-3.0, like upstream. If you share the APK, the source must be shared too.
