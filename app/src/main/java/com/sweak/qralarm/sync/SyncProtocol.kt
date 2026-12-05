package com.sweak.qralarm.sync

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

/*
 * Phone <-> Touch Lite sync: pure protocol code (no Android), so it is unit-tested on the JVM.
 *
 * Every message is signed with HMAC-SHA256 using a 256-bit key both devices got from a one-time
 * pairing code. The home server only relays messages and can't forge or change them.
 */

/** What a pairing code carries. Shown as a QR code on one device, scanned or pasted on the other. */
data class SyncPairing(
    val groupId: String,
    val key: ByteArray,
    val serverUrl: String?,
    /**
     * Made by a debug build (the "twin"). Debug and release builds never share a pairing, so a
     * test ring can't stop the owner's real alarm. Codes without the flag are release pairings.
     */
    val isTest: Boolean = false
) {
    fun toUri(): String = buildString {
        append("qralarmsync://pair?g=").append(groupId)
        append("&k=").append(SyncCrypto.b64(key))
        if (!serverUrl.isNullOrBlank()) {
            append("&s=").append(URLEncoder.encode(serverUrl, "UTF-8"))
        }
        if (isTest) append("&test=1")
    }

    /** Short tag that identifies the group in BLE adverts without revealing anything. */
    val groupTag: ByteArray get() = SyncCrypto.sha256(groupId.toByteArray()).copyOf(2)

    override fun equals(other: Any?): Boolean =
        other is SyncPairing && other.groupId == groupId && other.key.contentEquals(key) &&
                other.serverUrl == serverUrl && other.isTest == isTest

    override fun hashCode(): Int = groupId.hashCode()

    companion object {
        fun create(serverUrl: String?, isTest: Boolean = false): SyncPairing = SyncPairing(
            groupId = SyncCrypto.b64(SyncCrypto.randomBytes(9)),
            key = SyncCrypto.randomBytes(32),
            serverUrl = serverUrl?.trim()?.takeIf { it.isNotEmpty() },
            isTest = isTest
        )

        /** Accepts the qralarmsync:// link, with or without surrounding whitespace. */
        fun parse(text: String): SyncPairing? {
            val trimmed = text.trim()
            val query = trimmed.substringAfter("qralarmsync://pair?", missingDelimiterValue = "")
            if (query.isEmpty()) return null
            val params = query.split('&').mapNotNull {
                val parts = it.split('=', limit = 2)
                if (parts.size == 2) parts[0] to parts[1] else null
            }.toMap()
            val groupId = params["g"]?.takeIf { it.length in 8..64 } ?: return null
            val key = params["k"]?.let { runCatching { SyncCrypto.unb64(it) }.getOrNull() }
                ?.takeIf { it.size == 32 } ?: return null
            val server = params["s"]?.let { URLDecoder.decode(it, "UTF-8") }
                ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            return SyncPairing(groupId, key, server, isTest = params["test"] == "1")
        }
    }
}

object SyncCrypto {
    private val random = SecureRandom()

    fun randomBytes(size: Int): ByteArray = ByteArray(size).also { random.nextBytes(it) }

    fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(data)
        }

    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    fun b64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun unb64(text: String): ByteArray = Base64.getUrlDecoder().decode(text)

    /** Compares MACs in constant time. */
    fun sameMac(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)
}

/**
 * Encrypts the shared code sheet for the `code_sheet` event (doc/adr/0003). Signatures keep sync
 * messages authentic, but the server can read them; the sheet's codes must stay secret, so they
 * travel encrypted with AES-256-GCM under a key derived from the pairing key.
 */
object CodeSheetCipher {
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128

    private fun key(pairing: SyncPairing): SecretKeySpec =
        SecretKeySpec(SyncCrypto.hmac(pairing.key, "qralarmsync/code-sheet".toByteArray()), "AES")

    /** Returns base64url(nonce || ciphertext). */
    fun seal(pairing: SyncPairing, plaintext: ByteArray): String {
        val nonce = SyncCrypto.randomBytes(NONCE_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, key(pairing), GCMParameterSpec(TAG_BITS, nonce))
            updateAAD(pairing.groupId.toByteArray())
        }
        return SyncCrypto.b64(nonce + cipher.doFinal(plaintext))
    }

    /** Null if [sealed] wasn't made with this pairing or was changed on the way. */
    fun open(pairing: SyncPairing, sealed: String): ByteArray? = runCatching {
        val bytes = SyncCrypto.unb64(sealed)
        if (bytes.size <= NONCE_BYTES) return null
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(
                Cipher.DECRYPT_MODE,
                key(pairing),
                GCMParameterSpec(TAG_BITS, bytes, 0, NONCE_BYTES)
            )
            updateAAD(pairing.groupId.toByteArray())
            doFinal(bytes, NONCE_BYTES, bytes.size - NONCE_BYTES)
        }
    }.getOrNull()
}

/**
 * The parts of an alarm that are kept the same on both devices. Ringtone, volume, codes and how
 * the alarm is stopped (require code, QR / code sheet, beacon / earbuds) stay local.
 */
@Serializable
data class SyncedAlarmConfig(
    val hour: Int,
    val minute: Int,
    /** ISO days of week (1 = Monday); empty means "once". */
    val days: List<Int> = emptyList(),
    val enabled: Boolean = true,
    val label: String? = null,
    /**
     * Per device since doc/adr/0002: never applied, and always sent as the default (so it is left
     * out of the JSON and of [fingerprint]). Kept so older builds still decode these messages.
     */
    val usesCode: Boolean = true,
    val emergency: Boolean = true,
    val snoozes: Int = 3,
    val snoozeMinutes: Int = 10,
    val skipUntil: Long? = null,
    val chain: List<Int> = emptyList(),
    val doNotLeave: Boolean = false,
    val powerOffGuard: Boolean = false,
    val blockVolumeDown: Boolean = false,
    val keepRingerOn: Boolean = false
) {
    /** Same alarm "slot": used to link alarms that already existed on both devices. */
    fun sameSlot(other: SyncedAlarmConfig): Boolean =
        hour == other.hour && minute == other.minute && days.sorted() == other.days.sorted()

    /** Identifies the shared settings; ignores [usesCode], which is per device (doc/adr/0002). */
    fun fingerprint(): String =
        SyncCrypto.b64(
            SyncCrypto.sha256(
                SyncProtocol.json.encodeToString(serializer(), copy(usesCode = true)).toByteArray()
            )
        ).take(16)
}

@Serializable
data class ScheduledRing(val syncId: String, val at: Long)

@Serializable
data class SyncEvent(
    /** Random id; receivers ignore an id they have already handled. */
    val id: String,
    val deviceId: String,
    val deviceName: String = "",
    val type: Type,
    val syncId: String? = null,
    /** When this ring started on the sending device. Ties ring events to one ring. */
    val ringStartedAt: Long? = null,
    val snoozedUntil: Long? = null,
    val reason: String? = null,
    val config: SyncedAlarmConfig? = null,
    /** For UPSERT / DELETE: newer edits win. */
    val editedAt: Long? = null,
    /** For SCHEDULE: the sender's next rings, for the server's missed-alarm watchdog. */
    val schedule: List<ScheduledRing>? = null,
    /** For CODE_SHEET: the sheet JSON, encrypted with [CodeSheetCipher]. */
    val sealedCodeSheet: String? = null,
    val sentAt: Long
) {
    @Serializable
    enum class Type {
        @SerialName("dismissed") DISMISSED,
        @SerialName("snoozed") SNOOZED,
        @SerialName("ringing") RINGING,
        @SerialName("upsert") UPSERT,
        @SerialName("delete") DELETE,
        @SerialName("schedule") SCHEDULE,
        @SerialName("code_sheet") CODE_SHEET
    }

    val isRingEvent: Boolean get() = type == Type.DISMISSED || type == Type.SNOOZED
}

/** What goes over the wire. [body] is the event JSON exactly as signed. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class SignedEnvelope(
    // Always written: the server checks it, and defaults are otherwise left out.
    @EncodeDefault val v: Int = 1,
    val group: String,
    val body: String,
    val sig: String
)

object SyncProtocol {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }

    /** Ring events older than this are ignored: they can only ever stop a ring that is happening. */
    const val MAX_RING_EVENT_AGE_MILLIS = 2 * 60 * 60 * 1000L

    /** Two rings are "the same ring" if they started at most this far apart. */
    const val SAME_RING_WINDOW_MILLIS = 3 * 60 * 1000L

    /** Clocks may disagree a little; events "from the future" beyond this are rejected. */
    const val MAX_CLOCK_SKEW_MILLIS = 10 * 60 * 1000L

    fun seal(pairing: SyncPairing, event: SyncEvent): SignedEnvelope {
        val body = json.encodeToString(SyncEvent.serializer(), event)
        val sig = SyncCrypto.hmac(pairing.key, signingInput(pairing.groupId, body))
        return SignedEnvelope(group = pairing.groupId, body = body, sig = SyncCrypto.b64(sig))
    }

    /** Returns the event if the envelope is authentic, for this group and fresh enough; else null. */
    fun open(pairing: SyncPairing, envelope: SignedEnvelope, nowMillis: Long): SyncEvent? {
        if (envelope.v != 1 || envelope.group != pairing.groupId) return null
        val expected = SyncCrypto.hmac(pairing.key, signingInput(pairing.groupId, envelope.body))
        val actual = runCatching { SyncCrypto.unb64(envelope.sig) }.getOrNull() ?: return null
        if (!SyncCrypto.sameMac(expected, actual)) return null

        val event = runCatching { json.decodeFromString(SyncEvent.serializer(), envelope.body) }
            .getOrNull() ?: return null

        if (event.sentAt - nowMillis > MAX_CLOCK_SKEW_MILLIS) return null
        if (event.isRingEvent && nowMillis - event.sentAt > MAX_RING_EVENT_AGE_MILLIS) return null
        return event
    }

    private fun signingInput(groupId: String, body: String): ByteArray =
        "qralarmsync/v1\n$groupId\n$body".toByteArray()

    /**
     * The shared id of a ring when the pairing has no server (doc/adr/0004): alarms set to the
     * same minute on both devices count as one alarm. Snooze and chain re-rings keep their
     * alarm's id. Built without String.format so both devices get the same ASCII digits whatever
     * their locale. The "t" prefix keeps it apart from server-assigned UUIDs.
     */
    fun timeSyncId(alarmHourOfDay: Int, alarmMinute: Int): String =
        "t" + alarmHourOfDay.toString().padStart(2, '0') + alarmMinute.toString().padStart(2, '0')

    /**
     * The safety rule: a remote stop / snooze only applies to the ring happening here if both
     * rings belong to the same linked alarm and started within [SAME_RING_WINDOW_MILLIS]. A sync
     * message can never start, delay or skip a ring on its own.
     *
     * Snooze (from 2 min) and chain (from 3 min) re-rings start inside that window, and a BLE
     * advert keeps going for minutes, so a message about the previous ring could also stop the
     * re-ring. [previousLocalRingStartedAt] (when this device's last stopped or snoozed ring of
     * the same alarm started) prevents that: the message must be nearer to this ring than to that one.
     */
    fun appliesToLocalRing(
        event: SyncEvent,
        localSyncId: String?,
        localRingStartedAt: Long?,
        previousLocalRingStartedAt: Long? = null
    ): Boolean {
        if (!event.isRingEvent) return false
        if (localSyncId == null || localRingStartedAt == null) return false
        if (event.syncId != localSyncId) return false
        val remoteStartedAt = event.ringStartedAt ?: return false
        val distance = abs(remoteStartedAt - localRingStartedAt)
        if (distance > SAME_RING_WINDOW_MILLIS) return false
        if (previousLocalRingStartedAt != null &&
            abs(remoteStartedAt - previousLocalRingStartedAt) < distance
        ) return false
        return true
    }
}

/** How config events from the other device are merged into this device's alarms. */
object ConfigMerge {

    data class LocalLinkedAlarm(val alarmId: Long, val syncId: String?, val config: SyncedAlarmConfig)

    sealed interface Decision {
        /** Update the local alarm linked to the event's syncId. */
        data class Update(val alarmId: Long) : Decision
        /** Link an existing local alarm to the event's syncId (and drop its old one), then update. */
        data class Relink(val alarmId: Long, val oldSyncId: String?) : Decision
        /** No local counterpart: create a new alarm. */
        data object Create : Decision
        /** Older than what this device already has, or ours wins the tie-break. */
        data object Ignore : Decision
    }

    /**
     * @param localAlarms every local alarm with its current link (if any)
     * @param remoteKnownSyncIds syncIds the other device has already sent us (those links are settled)
     * @param lastEditedAt when the event's syncId was last edited as far as this device knows
     */
    fun decideUpsert(
        syncId: String,
        config: SyncedAlarmConfig,
        editedAt: Long,
        localAlarms: List<LocalLinkedAlarm>,
        remoteKnownSyncIds: Set<String>,
        lastEditedAt: Long?
    ): Decision {
        localAlarms.firstOrNull { it.syncId == syncId }?.let { linked ->
            return if (lastEditedAt == null || editedAt > lastEditedAt) Decision.Update(linked.alarmId)
            else Decision.Ignore
        }

        // Both devices had this alarm before pairing: link instead of duplicating. Either the local
        // one has no link yet, or both sides made up an id at the same time - the smaller id wins on
        // both devices, so they agree without talking.
        val sameSlot = localAlarms.filter { it.config.sameSlot(config) }
        sameSlot.firstOrNull { it.syncId == null }?.let { return Decision.Relink(it.alarmId, null) }
        sameSlot.firstOrNull { it.syncId != null && it.syncId !in remoteKnownSyncIds }?.let {
            return if (syncId < it.syncId!!) Decision.Relink(it.alarmId, it.syncId) else Decision.Ignore
        }
        return Decision.Create
    }
}
