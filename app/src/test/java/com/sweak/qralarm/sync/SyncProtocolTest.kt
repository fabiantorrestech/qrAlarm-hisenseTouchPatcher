package com.sweak.qralarm.sync

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import com.sweak.qralarm.sync.ConfigMerge.Decision
import com.sweak.qralarm.sync.ConfigMerge.LocalLinkedAlarm
import org.junit.Test

class SyncProtocolTest {

    private val now = 1_800_000_000_000L
    private val pairing = SyncPairing.create(serverUrl = "http://192.168.1.20:8787")

    private fun dismissed(syncId: String = "alarm-a", startedAt: Long = now - 60_000, sentAt: Long = now) =
        SyncEvent(
            id = "e1", deviceId = "phone", type = SyncEvent.Type.DISMISSED,
            syncId = syncId, ringStartedAt = startedAt, sentAt = sentAt
        )

    @Test
    fun `pairing link round trips`() {
        val parsed = SyncPairing.parse("  " + pairing.toUri() + "\n")
        assertThat(parsed).isEqualTo(pairing)
        assertThat(SyncPairing.parse("hello")).isNull()
        assertThat(SyncPairing.parse("qralarmsync://pair?g=abcdefgh&k=short")).isNull()
    }

    @Test
    fun `signed events open and tampered ones do not`() {
        val envelope = SyncProtocol.seal(pairing, dismissed())
        assertThat(SyncProtocol.open(pairing, envelope, now)).isEqualTo(dismissed())
        // The server requires the version field on the wire:
        val wire = SyncProtocol.json.encodeToString(SignedEnvelope.serializer(), envelope)
        assertThat(wire.contains("\"v\":1")).isTrue()

        val tampered = envelope.copy(body = envelope.body.replace("alarm-a", "alarm-b"))
        assertThat(SyncProtocol.open(pairing, tampered, now)).isNull()

        val otherGroup = SyncPairing.create(null)
        assertThat(SyncProtocol.open(otherGroup, envelope, now)).isNull()
        val sameGroupWrongKey = otherGroup.copy(groupId = pairing.groupId)
        assertThat(SyncProtocol.open(sameGroupWrongKey, envelope, now)).isNull()
    }

    @Test
    fun `old ring events and events from the future are rejected`() {
        val old = SyncProtocol.seal(pairing, dismissed(sentAt = now - 3 * 60 * 60 * 1000L))
        assertThat(SyncProtocol.open(pairing, old, now)).isNull()

        val future = SyncProtocol.seal(pairing, dismissed(sentAt = now + 60 * 60 * 1000L))
        assertThat(SyncProtocol.open(pairing, future, now)).isNull()

        // Config edits stay valid for a device that was offline for days:
        val oldEdit = SyncEvent(
            id = "e2", deviceId = "phone", type = SyncEvent.Type.UPSERT, syncId = "a",
            config = SyncedAlarmConfig(7, 0), editedAt = now - 86_400_000L * 3,
            sentAt = now - 86_400_000L * 3
        )
        assertThat(SyncProtocol.open(pairing, SyncProtocol.seal(pairing, oldEdit), now)).isNotNull()
    }

    @Test
    fun `remote stop only applies to the same alarm ringing at the same time`() {
        val event = dismissed(startedAt = now)
        assertThat(SyncProtocol.appliesToLocalRing(event, "alarm-a", now + 40_000)).isTrue()
        assertThat(SyncProtocol.appliesToLocalRing(event, "alarm-b", now)).isFalse()
        assertThat(SyncProtocol.appliesToLocalRing(event, "alarm-a", null)).isFalse()
        // A chained follow-up ring 5 minutes later is a different ring:
        assertThat(SyncProtocol.appliesToLocalRing(event, "alarm-a", now + 5 * 60_000)).isFalse()

        val ringing = event.copy(type = SyncEvent.Type.RINGING)
        assertThat(SyncProtocol.appliesToLocalRing(ringing, "alarm-a", now)).isFalse()
    }

    @Test
    fun `ble packet round trips and rejects forgeries`() {
        val event = dismissed(startedAt = now).copy(
            type = SyncEvent.Type.SNOOZED, snoozedUntil = now + 10 * 60_000
        )
        val bytes = BlePacket.encode(pairing, event)!!
        assertThat(bytes.size).isEqualTo(BlePacket.SIZE)

        val decoded = BlePacket.decode(pairing, bytes)!!
        assertThat(decoded.type).isEqualTo(SyncEvent.Type.SNOOZED)
        assertThat(decoded.syncTag).isEqualTo(BlePacket.syncTag("alarm-a"))
        assertThat(decoded.ringStartedMinute).isEqualTo((now / 60_000L).toInt())
        assertThat(decoded.snoozeMinutes).isEqualTo(10)

        val forged = bytes.copyOf().also { it[9] = (it[9] + 1).toByte() }
        assertThat(BlePacket.decode(pairing, forged)).isNull()
        assertThat(BlePacket.decode(SyncPairing.create(null), bytes)).isNull()
    }

    @Test
    fun `alarms that existed on both devices get linked, not duplicated`() {
        val seven = SyncedAlarmConfig(hour = 7, minute = 0, days = listOf(1, 2, 3, 4, 5))
        val local = listOf(
            LocalLinkedAlarm(alarmId = 1, syncId = null, config = seven.copy(days = listOf(5, 4, 3, 2, 1))),
            LocalLinkedAlarm(alarmId = 2, syncId = "x-linked", config = SyncedAlarmConfig(8, 30))
        )
        assertThat(ConfigMerge.decideUpsert("remote", seven, now, local, emptySet(), null))
            .isEqualTo(Decision.Relink(alarmId = 1, oldSyncId = null))

        assertThat(ConfigMerge.decideUpsert("new", SyncedAlarmConfig(6, 15), now, local, emptySet(), null))
            .isEqualTo(Decision.Create)
    }

    @Test
    fun `both devices invent ids at once and agree on the smaller one`() {
        val seven = SyncedAlarmConfig(7, 0)
        val onPhone = listOf(LocalLinkedAlarm(1, "bbb", seven))
        val onTouch = listOf(LocalLinkedAlarm(9, "aaa", seven))

        // Touch's "aaa" reaches the phone: the phone adopts it.
        assertThat(ConfigMerge.decideUpsert("aaa", seven, now, onPhone, emptySet(), null))
            .isEqualTo(Decision.Relink(alarmId = 1, oldSyncId = "bbb"))
        // Phone's "bbb" reaches the Touch: the Touch keeps "aaa".
        assertThat(ConfigMerge.decideUpsert("bbb", seven, now, onTouch, emptySet(), null))
            .isEqualTo(Decision.Ignore)
    }

    @Test
    fun `newer edits win`() {
        val local = listOf(LocalLinkedAlarm(1, "a", SyncedAlarmConfig(7, 0)))
        assertThat(ConfigMerge.decideUpsert("a", SyncedAlarmConfig(7, 5), now, local, setOf("a"), now - 1))
            .isEqualTo(Decision.Update(1))
        assertThat(ConfigMerge.decideUpsert("a", SyncedAlarmConfig(7, 5), now, local, setOf("a"), now))
            .isEqualTo(Decision.Ignore)
    }

    @Test
    fun `fingerprint changes only when synced fields change`() {
        val a = SyncedAlarmConfig(7, 0, chain = listOf(5))
        assertThat(a.fingerprint()).isEqualTo(a.copy().fingerprint())
        assertThat(a.fingerprint() == a.copy(chain = listOf(10)).fingerprint()).isFalse()
    }
}
