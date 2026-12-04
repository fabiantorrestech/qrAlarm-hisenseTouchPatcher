# 2. Keep dismiss criteria per device

Date: 2026-12-04

## Status

Accepted

## Context

Linked alarms on the phone and the Touch Lite share a `SyncedAlarmConfig`. Until now that included `usesCode`, so turning "require code" off on one device turned it off on the other. The two devices prove wakefulness differently: the Touch Lite has no camera and uses a printed code sheet, a BLE beacon or wired earbuds, while the phone can scan QR codes and may also use the code sheet. The owner wants times and alarm settings shared, but wants to choose how each device's ring is stopped on that device. Older builds already in use still read and write `usesCode`, and each device keeps a local fingerprint of the last config it sent so it only republishes real changes.

## Decision

We will treat "require code" and the dismiss method (QR, code sheet or either) as local to each device. New builds no longer apply `usesCode` from a received config and always send the default value (`true`, which the encoder omits), so the field drops out of the fingerprint and two devices with different local values never trade updates. The field stays in `SyncedAlarmConfig` so older peers keep decoding messages. An alarm created on this device from a remote config starts with "require code" on and this device's default dismiss method.

## Consequences

Each device can require a different proof for the same ring, while time, days, snooze, chain, emergency and the special settings stay in step. A device still on an older build will set "require code" on for linked alarms whenever a new build sends a config, which errs on the strict side; both devices should be upgraded together. Bringing per-device criteria back into the shared config later would need a protocol version bump, because the field now carries no meaning.
