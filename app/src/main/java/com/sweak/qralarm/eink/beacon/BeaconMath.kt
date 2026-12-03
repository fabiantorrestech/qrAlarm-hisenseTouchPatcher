package com.sweak.qralarm.eink.beacon

import kotlinx.serialization.Serializable

/** A paired beacon: how to recognize it and how strong its signal must be to count as "touched". */
@Serializable
data class BeaconConfig(
    val key: String,
    val label: String,
    val address: String,
    val calibratedMedianRssi: Int,
    val thresholdRssi: Int
)

object BeaconIdentity {
    const val APPLE_COMPANY_ID = 0x004C
    const val EDDYSTONE_SERVICE_UUID_16 = 0xFEAA

    /**
     * Prefers a stable beacon identity (iBeacon UUID/major/minor or Eddystone UID) over the
     * Bluetooth address, because some tags rotate their address.
     */
    fun keyFor(appleManufacturerData: ByteArray?, eddystoneServiceData: ByteArray?, address: String): String =
        parseIBeacon(appleManufacturerData)
            ?: parseEddystoneUid(eddystoneServiceData)
            ?: "mac:${address.uppercase()}"

    /** iBeacon payload after the company id: 0x02 0x15, UUID(16), major(2), minor(2), tx(1). */
    fun parseIBeacon(data: ByteArray?): String? {
        if (data == null || data.size < 23) return null
        if (data[0] != 0x02.toByte() || data[1] != 0x15.toByte()) return null
        val uuid = data.copyOfRange(2, 18).toHex()
        val major = ((data[18].toInt() and 0xFF) shl 8) or (data[19].toInt() and 0xFF)
        val minor = ((data[20].toInt() and 0xFF) shl 8) or (data[21].toInt() and 0xFF)
        val formattedUuid = buildString {
            append(uuid, 0, 8); append('-')
            append(uuid, 8, 12); append('-')
            append(uuid, 12, 16); append('-')
            append(uuid, 16, 20); append('-')
            append(uuid, 20, 32)
        }
        return "ibeacon:$formattedUuid:$major:$minor"
    }

    /** Eddystone-UID frame: 0x00, tx(1), namespace(10), instance(6). */
    fun parseEddystoneUid(data: ByteArray?): String? {
        if (data == null || data.size < 18) return null
        if (data[0] != 0x00.toByte()) return null
        return "eddystone:${data.copyOfRange(2, 12).toHex()}:${data.copyOfRange(12, 18).toHex()}"
    }

    private fun ByteArray.toHex(): String =
        joinToString("") { "%02X".format(it.toInt() and 0xFF) }
}

/** Rolling window of RSSI samples; the median ignores single spikes. */
class RssiWindow(private val windowMillis: Long) {
    private val samples = ArrayDeque<Pair<Long, Int>>()

    fun add(timeMillis: Long, rssi: Int) {
        samples.addLast(timeMillis to rssi)
        prune(timeMillis)
    }

    fun prune(nowMillis: Long) {
        while (samples.isNotEmpty() && nowMillis - samples.first().first > windowMillis) {
            samples.removeFirst()
        }
    }

    val size: Int get() = samples.size

    fun median(): Int? = median(samples.map { it.second })

    fun clear() = samples.clear()

    companion object {
        fun median(values: List<Int>): Int? {
            if (values.isEmpty()) return null
            val sorted = values.sorted()
            val mid = sorted.size / 2
            return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
        }
    }
}

object BeaconProximity {
    const val WINDOW_MILLIS = 2_500L
    const val MIN_SAMPLES = 4
    const val CALIBRATION_MILLIS = 5_000L
    const val THRESHOLD_MARGIN_DB = 6
    const val MIN_CALIBRATION_SAMPLES = 5

    /** Threshold a little below what was measured while touching the tag. */
    fun thresholdFor(calibratedMedianRssi: Int): Int =
        (calibratedMedianRssi - THRESHOLD_MARGIN_DB).coerceAtMost(-20)

    fun isTouching(window: RssiWindow, thresholdRssi: Int): Boolean {
        if (window.size < MIN_SAMPLES) return false
        val median = window.median() ?: return false
        return median >= thresholdRssi
    }
}
