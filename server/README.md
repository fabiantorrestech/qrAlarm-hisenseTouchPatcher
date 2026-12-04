# QRAlarm sync server

A tiny program for a computer at home. It relays "alarm stopped / snoozed" messages between the phone and the Touch Lite within about a second, and keeps alarm settings in sync. It works on your home network without internet access.

It **can't** stop your alarms by itself: every message is signed with a key that only your two devices have. If the server is off, the devices still sync stops over Bluetooth, and both alarms always ring on their own.

It also has a **missed-alarm watchdog**: if a device said an alarm would ring and the device never reported ringing, the server beeps and shows a red warning on its status page.

## Run it

1. Download the binary for your computer from the GitHub Actions run (artifact `qralarm-sync-server`):
   - `qralarm-sync-server-windows-amd64.exe`
   - `qralarm-sync-server-macos-arm64` / `-macos-amd64`
   - `qralarm-sync-server-linux-amd64` / `-linux-arm64` (also works on a Raspberry Pi)
2. Start it. On macOS or Linux, run `chmod +x` on the file first.
   ```sh
   ./qralarm-sync-server
   ```
   It prints the address to enter in the app, for example `http://192.168.1.20:8787`.
3. Allow it through the firewall when asked (private networks only).
4. Open that address in a browser to see the status page.
5. In the app, open **Menu → Device setup → Sync with your other device**, enter the address and tap **Save & test** on both devices.

The address should stay the same: give the computer a fixed IP (DHCP reservation) in your router.

## Options

| Flag | Default | Meaning |
|---|---|---|
| `-addr` | `:8787` | Address and port to listen on |
| `-data` | `qralarm-sync.json` | File that keeps messages across restarts. Pass an empty value to keep them in memory only |
| `-alert-cmd` | none | Command run when a device misses an alarm, e.g. to play a sound |

Alert command examples:

```sh
# macOS
./qralarm-sync-server -alert-cmd 'afplay /System/Library/Sounds/Sosumi.aiff; afplay /System/Library/Sounds/Sosumi.aiff'
# Linux
./qralarm-sync-server -alert-cmd 'paplay /usr/share/sounds/freedesktop/stereo/alarm-clock-elapsed.oga'
```

```bat
:: Windows
qralarm-sync-server-windows-amd64.exe -alert-cmd "powershell -c [console]::beep(1000,1500)"
```

## Start it automatically

- **Windows:** in Task Scheduler, create a task that runs at log on and starts the `.exe` (set "Start in" to its folder).
- **macOS:** add the binary to **System Settings → General → Login Items**, or use a launchd agent.
- **Linux:** use a systemd user unit:
  ```ini
  # ~/.config/systemd/user/qralarm-sync.service
  [Service]
  ExecStart=%h/qralarm-sync-server -data %h/.qralarm-sync.json
  Restart=always
  [Install]
  WantedBy=default.target
  ```
  Then run `systemctl --user enable --now qralarm-sync`.

## Build it yourself

```sh
cd server && go test ./... && go build
```

It uses only the Go standard library.
