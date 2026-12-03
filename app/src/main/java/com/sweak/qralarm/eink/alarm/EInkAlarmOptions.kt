package com.sweak.qralarm.eink.alarm

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * E-ink fork: per-alarm settings that upstream QRAlarm doesn't have. Stored as one JSON column
 * (`alarm.einkOptionsJson`) so new options never need another database migration.
 *
 * The code sheet is always accepted when an alarm requires a code; these flags only add methods.
 */
@Serializable
data class EInkAlarmOptions(
    val isBeaconDisarmEnabled: Boolean = true,
    val isHeadphoneDisarmEnabled: Boolean = false,
    val isDoNotLeaveEnabled: Boolean = false,
    val isPowerOffGuardEnabled: Boolean = false,
    val isBlockVolumeDownEnabled: Boolean = false,
    val isKeepRingerOnEnabled: Boolean = false,
    /** Follow-up rings: each entry is minutes after the previous ring was stopped. */
    val chainDelaysMinutes: List<Int> = emptyList()
) {
    val needsAccessibilityService: Boolean
        get() = isPowerOffGuardEnabled || isDoNotLeaveEnabled

    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        const val MAX_CHAINED_RINGS = 5
        val CHAIN_DELAY_CHOICES_MINUTES = listOf(3, 5, 10, 15, 20, 30)

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        /** Never throws: unreadable or missing JSON gives the defaults. */
        fun decode(text: String?): EInkAlarmOptions {
            if (text.isNullOrBlank()) return EInkAlarmOptions()
            return try {
                json.decodeFromString(serializer(), text)
            } catch (_: Exception) {
                EInkAlarmOptions()
            }
        }
    }
}
