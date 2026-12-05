# 4. Match rings by alarm time when paired without a server

Date: 2026-12-05

## Status

Proposed

## Context

The owner wants a ring stopped or snoozed on the phone to stop or snooze the matching ring on the Hisense Touch, and the other way round, using Bluetooth only, because the home sync server is not running yet. The sync code already sends stop and snooze as short signed BLE adverts and scans for them while a ring is on. But a ring only takes part when its alarm has a shared sync id, and those ids are handed out in `SyncCoordinator.publishConfig`, which returns early when the pairing has no server URL (`SyncCoordinator.kt`, the `serverUrl == null` checks). So with a Bluetooth-only pairing no alarm ever gets a sync id and the BLE path never runs. The two devices create their alarms separately, so nothing else tells them which alarm on one side is "the same" alarm on the other. A BLE advert holds about 20 bytes, so alarm settings cannot travel over it.

## Decision

When a pairing has no server URL, we will derive a ring's sync id from its alarm's scheduled time of day (hour and minute, in the device's local time), so the phone and the Touch treat alarms set for the same minute as one shared alarm. The id is the letter `t` and the time as four ASCII digits (`t0530`), so it can never equal a server-assigned UUID. The existing BLE packet and its signature stay as they are; only where the sync id comes from changes, and only for serverless pairings. A pairing with a server keeps using the server-assigned ids. The "same ring" check by ring start time gains one rule, for both kinds of pairing: a message must have started nearer to the ring now happening than to this device's previous stopped or snoozed ring of the same alarm. We chose this over sending alarm settings over Bluetooth, which would need a new connection-based transport, and over requiring the server, which the owner has not set up.

## Consequences

Stop and snooze propagation works between the two devices with no server, using code paths that already exist, and it needs no extra setup beyond pairing. The cost is that matching is by convention: the owner has to set the alarm to the same minute on both devices, and two alarms at the same minute on one device would both match a ring from the other. A snoozed or chained re-ring keeps its alarm's time-of-day id. The 3-minute ring-start window alone does not keep a re-ring apart from the ring before it, because snoozes start at 2 minutes, chain delays at 3, and a stop advert keeps going for 10 minutes; the nearest-ring rule does, using the start time of the last ring this device stopped or snoozed. Snooze lengths are not shared without a server, so if they differ on the two devices the re-rings drift apart and each simply rings on its own. A device with a server address and one without use different ids and never match, so both devices need the same server setting. Moving such a pairing to a server later changes its alarms' ids, which is harmless because ids only need to agree while a ring is on.
