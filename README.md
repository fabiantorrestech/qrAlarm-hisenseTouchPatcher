

<p align="center">
   <img src="./fastlane/metadata/android/en-US/images/icon.png" width="192" height="192"/>
</p>

<h1 align="center"><b>QRAlarm</b></h1>

> ## About this fork
>
> This fork of QRAlarm has two builds, made from the same code by GitHub Actions:
> - **`QRAlarm-EInk`** for the Hisense Touch Lite, which has no camera. Alarms are stopped with a printed code sheet, a BLE beacon or wired earbuds. It also has an e-ink theme.
> - **`QRAlarm-Phone`** for a normal phone, with QR codes. It installs next to QRAlarm and QRAlarm Pro.
>
> Both builds have:
> - Pro-style features: block volume down, keep ringer on, do not leave, power-off guard, alarms chain
> - Shizuku one-tap grants and an alarm guard
> - **phone <-> Touch sync**: stop or snooze an alarm on one device and the same ring stops or snoozes on the other. Alarm times and settings stay the same on both.
>
> ### Home sync server
> [`server/`](server/README.md) is a tiny program for a PC, Mac or Raspberry Pi at home. With it, a stop on one device reaches the other in **under a second**.
> - **Network:** it only needs your home network, no internet.
> - **Security:** messages are signed with a key only your two devices have, so the server can't stop or change your alarms.
> - **Watchdog:** if a device said an alarm would ring and it never reported ringing, the server beeps and shows a warning on its status page.
> - **Without it:** if the server is off, the devices still sync over Bluetooth, and every alarm always rings on its own.
>
> Quick start:
> 1. Download `qralarm-sync-server` from the latest green [Actions run](../../actions) and run the binary for your OS.
> 2. Enter the address it prints (e.g. `http://192.168.1.20:8787`) in the app under **Menu → Device setup → Sync**.
> 3. Pair the devices: create the code on the Touch and scan it with the phone's camera.
>
> More: [EINK_FORK.md](EINK_FORK.md) (setup and building), [server/README.md](server/README.md) (server options and autostart), [docs/HARDWARE_TEST_PLAN.md](docs/HARDWARE_TEST_PLAN.md) (device test checklist).
>
> Everything below is the upstream README.

Say goodbye to oversleeping with QRAlarm! 🚀

QRAlarm - QR Code Alarm Clock is an effective and smart alarm clock that gets you out of bed by making you scan the QR or Barcode to turn off the alarm! This makes it perfect for both heavy sleepers and productive early risers! 🔝

Have you ever...

⏰ ...found yourself caught in the “snooze loop” where you kept snoozing the alarm while never getting up?

😴 ...turned off your alarm giving yourself those mythical “5 more minutes” just to fall back asleep again and oversleep?

📝 ...wanted to start off the day earlier to get your tasks done but you simply couldn’t leave your bed in the morning?

Then QRAlarm is perfect for you! 🫵

QRAlarm is not just another alarm clock app - the QR alarm mission functionality is there to help you always get up on time! Because a strong and innovative alarm clock does not only wake you up - it makes sure that you GET UP! 🙌

If you are seeking to:

- Fight with oversleeping,
- Break your snooze habits,
- Improve your morning productivity,
- Build your perfect morning routine,
- Stay healthy and happy,

Then you have found the perfect alarm clock application - this is your new life hack! 📈

QRAlarm is a simple and lightweight alarm clock! Don't worry about low memory in your phone - QRAlarm is only around 15 MB making it perfect fit for everyone, no matter the device! 📱

QRAlarm has a simple, clean and intuitive user interface that makes the experience easy and seamless! You will feel at ease using QRAlarm as it does not overwhelm the user with bloated functions. QRAlarm is uncluttered, clear and beautiful! ✨

Download the app now, set up and configure your alarms and let QRAlarm work its magic! 🪄

<p align="center">
   <a href="https://play.google.com/store/apps/details?id=com.sweak.qralarm"><img src="https://play.google.com/intl/en_us/badges/images/generic/en_badge_web_generic.png" alt="Get it on Google Play" height=80/></a>
   <a href="https://f-droid.org/packages/com.sweak.qralarm/"><img src="https://fdroid.gitlab.io/artwork/badge/get-it-on-en.svg" alt="Get it on F-Droid" height=80/></a>
   <a href="https://apt.izzysoft.de/fdroid/index/apk/com.sweak.qralarm/"><img src="https://gitlab.com/IzzyOnDroid/repo/-/raw/master/assets/IzzyOnDroid.png" alt="Get it on IzzyOnDroid" height=80/></a>
</p>

## Screenshots
<p>  
   <img src="./fastlane/metadata/android/en-US/images/phoneScreenshots/Promo 1.png" width="210" height="470"/>  
   <img src="./fastlane/metadata/android/en-US/images/phoneScreenshots/Promo 2.png" width="210" height="470"/>  
   <img src="./fastlane/metadata/android/en-US/images/phoneScreenshots/Promo 3.png" width="210" height="470"/>  
   <img src="./fastlane/metadata/android/en-US/images/phoneScreenshots/Promo 4.png" width="210" height="470"/>  
   <img src="./fastlane/metadata/android/en-US/images/phoneScreenshots/Promo 5.png" width="210" height="470"/>
</p>  

## Setup
* Download [qralarm-android-signed.apk](https://github.com/sweakpl/qralarm-android/releases),
* Put it e.g. in a `Downloads` folder in Your Android device,
* Go to the `Downloads` folder on the Android device,
* Tap the file and install - the app doesn't require any special permissions,

or get it on [Google Play](https://play.google.com/store/apps/details?id=com.sweak.qralarm), [F-Droid](https://f-droid.org/packages/com.sweak.qralarm/) or [IzzyOnDroid](https://apt.izzysoft.de/fdroid/index/apk/com.sweak.qralarm/).

## APK Signature Verification

All official open-source releases of QRAlarm are signed with the following SHA-256 fingerprint:
`9D:88:90:E1:97:16:01:D1:E4:E5:A1:C0:0F:F1:E3:A1:54:38:10:D2:8E:1C:5B:E4:D2:B5:C0:89:64:B1:81:57`

You can verify an APK’s signature with:
`keytool -printcert -jarfile qralarm-android-signed.apk`
