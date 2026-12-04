# 3. Share the code sheet encrypted through the sync server

Date: 2026-12-04

## Status

Accepted

## Context

The phone may now also be stopped with the printed code sheet, and the owner wants one printed sheet that works on both devices. The sheet is 80 random 8-digit codes, not derived from a seed, so the whole sheet has to travel. Sync messages are signed with HMAC-SHA256 under the pairing key but are not encrypted: the home server, and anyone who can read its JSON file or the LAN traffic, can read event bodies. BLE adverts carry about 20 bytes, far too little for a sheet. The server prunes events it does not know after 48 hours.

## Decision

We will add a `code_sheet` sync event whose payload is the serialized sheet encrypted with AES-256-GCM under a key derived from the pairing key (`HMAC-SHA256(pairingKey, "qralarmsync/code-sheet")`), with a random 96-bit nonce and the group id as associated data. The event is still signed like every other event. It travels through the home server only. Each device publishes its sheet after pairing and whenever it generates a new one, and keeps whichever sheet has the newer creation time. The server keeps only the latest `code_sheet` event per group instead of pruning it after 48 hours.

## Consequences

One printout serves both devices, and regenerating on either device replaces the sheet on both. The server only ever stores ciphertext, so it learns that a sheet exists but not its codes. Without a home server the sheet cannot be shared and each device has to generate its own, which is a gap an offline QR transfer could fill later. Anyone holding the pairing key can decrypt the sheet, which matches the trust already placed in that key to stop alarms. Older builds ignore the new event type, and the server change has to be deployed for sheets to survive a device being offline for more than 48 hours.
