package com.sweak.qralarm.eink.ringing

import android.content.Context
import android.content.SharedPreferences

/**
 * E-ink fork: alarms owed a re-ring because another alarm took over their ring ([RingTakeover]).
 * [OwedRingRearm] arms them once nothing rings any more.
 *
 * Like [RingInProgressMarker]: synchronous commit() in device-protected storage, so an entry is on
 * disk before the new ring goes on, survives process death and is readable before the first
 * unlock. One entry per alarm (a newer takeover of the same alarm replaces it). Never throws: a
 * storage failure must not break a ring.
 */
object OwedRingStore {

    data class Entry(
        val alarmId: Long,
        /** The alarm whose delivery took the ring over. Only logged. */
        val byAlarmId: Long,
        val owedSinceMillis: Long,
        /** The taken-over ring was silent (silent test mode), so its re-ring must be too. */
        val isSilent: Boolean
    )

    private const val PREFS_NAME = "qralarm_owed_rings"
    private const val KEY_PREFIX = "owed_"

    // Makes "read, then write or remove" one step across threads:
    private val lock = Any()

    /** All entries, oldest first. */
    fun readAll(context: Context): List<Entry> = synchronized(lock) {
        try {
            prefs(context).all.mapNotNull { (key, value) ->
                if (!key.startsWith(KEY_PREFIX)) return@mapNotNull null
                parse(alarmId = key.removePrefix(KEY_PREFIX).toLongOrNull(), value = value as? String)
            }.sortedBy { it.owedSinceMillis }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun read(context: Context, alarmId: Long): Entry? = synchronized(lock) {
        try {
            parse(alarmId = alarmId, value = prefs(context).getString(key(alarmId), null))
        } catch (_: Exception) {
            null
        }
    }

    /** Adds [entry], replacing one for the same alarm. False if it couldn't be written. */
    fun put(context: Context, entry: Entry): Boolean = synchronized(lock) {
        try {
            val value = "${entry.byAlarmId};${entry.owedSinceMillis};${entry.isSilent}"
            prefs(context).edit().putString(key(entry.alarmId), value).commit()
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Removes the entry of [alarmId] and returns it; null if there was none (an unreadable one is
     * removed too).
     */
    fun remove(context: Context, alarmId: Long): Entry? = synchronized(lock) {
        try {
            val prefs = prefs(context)
            if (!prefs.contains(key(alarmId))) return null
            val entry = read(context, alarmId)
            // Retried once: an entry left on disk would ring the alarm again later.
            prefs.edit().remove(key(alarmId)).commit() || prefs.edit().remove(key(alarmId)).commit()
            entry
        } catch (_: Exception) {
            null
        }
    }

    private fun parse(alarmId: Long?, value: String?): Entry? {
        if (alarmId == null || value == null) return null
        val parts = value.split(';')
        if (parts.size != 3) return null
        return Entry(
            alarmId = alarmId,
            byAlarmId = parts[0].toLongOrNull() ?: return null,
            owedSinceMillis = parts[1].toLongOrNull() ?: return null,
            isSilent = parts[2].toBooleanStrictOrNull() ?: return null
        )
    }

    private fun key(alarmId: Long) = "$KEY_PREFIX$alarmId"

    private fun prefs(context: Context): SharedPreferences =
        context.createDeviceProtectedStorageContext()
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
