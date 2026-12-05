# QRAlarm E-Ink fork: project context for agents

Fork of QRAlarm (GPL-3.0, Kotlin, Jetpack Compose, Hilt, Room, DataStore, WorkManager) for the Hisense Touch e-ink phone, plus a phone build. Overview and feature list: `EINK_FORK.md`. Design decisions: `doc/adr/`.

## Builds
| Flavor | App id | For | Camera |
|---|---|---|---|
| `eink` | `com.sweak.qralarm.eink` | Hisense Touch (model `HITV205N`, Touch OS 1.0, Android 11 / API 30, no camera) | no |
| `phone` | `com.sweak.qralarm.sync` | User's phone (Nothing Phone 3) | yes |

- `BuildConfig.USES_CAMERA`, `BuildConfig.IS_EINK_DEVICE` per flavor. Runtime camera answer: `eink/DeviceProfile.kt`.
- Debug builds: app id gets `.debug` (the "twin", installs beside the real app).
- Release signing: `keystore.properties` or `SIGNING_*` env vars (CI). No key on this PC.

## Commands (Windows, from the repo root)
- Build + unit tests: `.\gradlew.bat assembleEinkDebug testEinkDebugUnitTest` (phone: `assemblePhoneDebug testPhoneDebugUnitTest`).
- Send build output to a log file outside the repo, e.g. `> $env:TEMP\qralarm-build.log 2>&1`, then read only errors or the tail.
- `local.properties` (gitignored, holds `sdk.dir`) must exist in every worktree: copy it from the main checkout.
- JDK 21 on PATH; compileSdk 37.1, minSdk 26, targetSdk 37.
- Silent test mode (alarms ring with no sound, vibration or volume/ringer/DND change; the debug twin is always silent): `adb shell content call --uri content://<appId>.diag --method silent_test --arg 120` (minutes, 0 = off, max 720). A release build's silent test rings don't sync (no stop sent or applied); the twin syncs only with test-build pairings.
- Event log + alarm state: `adb shell content call --uri content://<appId>.diag --method dump` (also logcat tag `QRAlarmDiag`). Code: `eink/diag/`.

## Code map (fork code lives under `app/src/main/java/com/sweak/qralarm/`)
| Area | Path |
|---|---|
| Scheduling (AlarmManager.setAlarmClock) | `alarm/QRAlarmManager.kt` |
| Ring delivery, late/early check | `alarm/service/AlarmService.kt`, `alarm/service/AlarmDeliveryValidator.kt` |
| Sound, vibration, volume | `alarm/service/session/RingingSession.kt`, `AlarmVolumeController.kt`, `core/ui/sound/AlarmRingtonePlayer.kt` |
| Alarm use cases | `core/domain/alarm/` (SetAlarm, RescheduleAlarms, SnoozeAlarm, DisableAlarm, ...) |
| Alarm editor | `features/add_edit_alarm/destinations/add_edit/` |
| Fork switches | `eink/EInkFork.kt` |
| Guard service + 15-min health worker | `eink/guard/` |
| Ringer/volume/DND enforcement while ringing | `eink/ringing/EInkRingingGuard.kt` |
| Fork settings (DataStore) | `eink/settings/EInkSettingsRepository.kt` |
| Shizuku grants | `eink/shizuku/` |
| Setup screen | `eink/setup/` |
| Code sheet, challenge, beacon, headset, hands-free | `eink/codesheet/`, `eink/challenge/`, `eink/beacon/`, `eink/headset/`, `eink/disarm/` |
| Chain, accessibility guard | `eink/chain/`, `eink/accessibility/` |
| Phone <-> Touch sync | `sync/` (server in `server/`, Go) |
| App start | `app/QRAlarmApplication.kt`, `app/activity/MainViewModel.kt` |

## Conventions
- Change upstream files as little as possible; fork logic goes under `eink/` and is called from upstream code with a one-line hook and an `// E-ink fork:` comment.
- New UI text: hardcoded English in fork files, or `strings.xml` with `tools:ignore="MissingTranslation"`.
- Prefer explicit, readable code; no new dependencies without the user's OK.
- No new tests unless asked. Updating existing tests that a change breaks is allowed.
- Never run adb or touch a device from an agent: only the orchestrator drives the Touch.
- Nothing may make sound or vibrate during testing (user's rule, 2026-12-04).

## Device facts (Hisense Touch, serial abd39d53)
- Hisense kills/freezes apps not in its own lists: `global/freez_white_list_apps`, `system/memory_clear_white_list`, `system/memory_clear_white_list_auto_clean`, `system/memory_clear_white_list_high_power` (comma / `pkg-0;` formats). Cleaner: `com.hmct.platform.core`.
- Hisense Auto-run ("Self-running management", `com.hmct.mobilesafe.tools.autorun/.AutoRunMainActivity`) shows up only as `restricted=true` (Forbided to autorun) / `restricted=false` (Allowed) on the `User 0:` line of `dumpsys package <pkg>`. No shell command or setting changes it; only that screen can.
- Stock clock `com.android.deskclock` accepts `SET_ALARM` / `DISMISS_ALARM`.

## How work runs (set 2026-12-04)
- `tiered-build`, profile **all-strong**: orchestrator Opus 5.5 (this session), implementers and reviewers Opus 5.5, nit cleanup Sonnet 5.5, plan check Fable 5.2.
- Rules: `~/.claude-personal/skills/tiered-build/pipeline.md`. Plan: `~/.claude-personal/plans/i-was-able-to-luminous-blum-of-4a13300d-1250-4e69-94f5-95c932f11354.md`.
- Implementers work in their own git worktree, commit there, and report the branch; the orchestrator merges. Max 2 at once.
- Every agent stops the background processes it started (Gradle daemons included: `.\gradlew.bat --stop`) before reporting. Reports are at most 30 lines.
- Project log and auto-mode decisions: `handoffContext/handoff.md` (never committed).
