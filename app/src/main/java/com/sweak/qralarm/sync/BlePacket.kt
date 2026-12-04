package com.sweak.qralarm.sync

import java.nio.ByteBuffer

/**
 * A ring event squeezed into one BLE advert (manufacturer data, 21 bytes), for when the devices
 * can't reach the home server. Signed with a truncated HMAC of the pairing key.
 *
 * Layout: magic 'Q' | type | groupTag(2) | syncTag(4) | ringStartedMinute(4) | snoozeMinutes(1) |
 *         mac(8)
 */
object BlePacket {
    /** "Reserved for testing" company id: fine for a private advert between our two apps. */
    const val MANUFACTURER_ID = 0xFFFF
    const val SIZE = 21
    private const val MAGIC: Byte = 'Q'.code.toByte()
    private const val TYPE_DISMISSED: Byte = 1
    private const val TYPE_SNOOZED: Byte = 2
    private const val MAC_SIZE = 8

    data class Decoded(
        val type: SyncEvent.Type,
        val syncTag: Int,
        val ringStartedMinute: Int,
        val snoozeMinutes: Int
    )

    fun syncTag(syncId: String): Int =
        ByteBuffer.wrap(SyncCrypto.sha256(syncId.toByteArray())).int

    fun encode(pairing: SyncPairing, event: SyncEvent): ByteArray? {
        val type = when (event.type) {
            SyncEvent.Type.DISMISSED -> TYPE_DISMISSED
            SyncEvent.Type.SNOOZED -> TYPE_SNOOZED
            else -> return null
        }
        val syncId = event.syncId ?: return null
        val startedAt = event.ringStartedAt ?: return null
        val snoozeMinutes = event.snoozedUntil?.let {
            ((it - event.sentAt) / 60_000L).coerceIn(0, 255).toInt()
        } ?: 0

        val head = ByteBuffer.allocate(SIZE - MAC_SIZE)
            .put(MAGIC)
            .put(type)
            .put(pairing.groupTag)
            .putInt(syncTag(syncId))
            .putInt((startedAt / 60_000L).toInt())
            .put(snoozeMinutes.toByte())
            .array()
        val mac = SyncCrypto.hmac(pairing.key, "qralarmsync/ble1".toByteArray() + head).copyOf(MAC_SIZE)
        return head + mac
    }

    /** Null unless the packet is ours, for this group, and its MAC checks out. */
    fun decode(pairing: SyncPairing, bytes: ByteArray?): Decoded? {
        if (bytes == null || bytes.size < SIZE) return null
        val packet = bytes.copyOf(SIZE)
        if (packet[0] != MAGIC) return null
        if (!packet.copyOfRange(2, 4).contentEquals(pairing.groupTag)) return null

        val head = packet.copyOf(SIZE - MAC_SIZE)
        val expected = SyncCrypto.hmac(pairing.key, "qralarmsync/ble1".toByteArray() + head)
            .copyOf(MAC_SIZE)
        if (!SyncCrypto.sameMac(expected, packet.copyOfRange(SIZE - MAC_SIZE, SIZE))) return null

        val buffer = ByteBuffer.wrap(packet)
        buffer.get() // magic
        val type = when (buffer.get()) {
            TYPE_DISMISSED -> SyncEvent.Type.DISMISSED
            TYPE_SNOOZED -> SyncEvent.Type.SNOOZED
            else -> return null
        }
        buffer.getShort() // group tag
        return Decoded(
            type = type,
            syncTag = buffer.int,
            ringStartedMinute = buffer.int,
            snoozeMinutes = buffer.get().toInt() and 0xFF
        )
    }
}
