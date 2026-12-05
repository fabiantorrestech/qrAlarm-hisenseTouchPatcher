package com.sweak.qralarm.eink.ringing

import android.content.Context
import android.content.SharedPreferences
import com.sweak.qralarm.eink.diag.AlarmEventLog

/**
 * E-ink fork: crash-safe "ring in progress" marker.
 *
 * Written when a ring starts and cleared when it legitimately ends (stop, dismiss, snooze). If the
 * process dies while an alarm rings, the marker survives, and [RingResume] rings that alarm again
 * on the next process start: by then the alarm's own time has already moved on (repeating) or it
 * is disabled (Once), so nothing else would ever ring it.
 *
 * Synchronous commit() in device-protected storage, so it is on disk before the ring goes on and
 * readable in a process started before the first unlock. One marker at a time: a ring that takes
 * over from another one replaces it. Never throws: a storage failure must not break an alarm.
 */
object RingInProgressMarker {

    data class Marker(
        val alarmId: Long,
        /** When the ring first started; kept across resumes, so the age bound covers all of them. */
        val startedAtMillis: Long,
        val isSnoozeAlarm: Boolean,
        val isSilent: Boolean,
        val resumeCount: Int
    )

    private const val PREFS_NAME = "qralarm_ring_marker"
    private const val KEY_ALARM_ID = "alarmId"
    private const val KEY_STARTED_AT = "startedAtMillis"
    private const val KEY_IS_SNOOZE = "isSnoozeAlarm"
    private const val KEY_IS_SILENT = "isSilent"
    private const val KEY_RESUME_COUNT = "resumeCount"

    // Makes "read, then clear or rewrite" one step across threads:
    private val lock = Any()

    fun read(context: Context): Marker? = synchronized(lock) {
        try {
            val prefs = prefs(context)
            if (!prefs.contains(KEY_ALARM_ID)) return null
            Marker(
                alarmId = prefs.getLong(KEY_ALARM_ID, 0L),
                startedAtMillis = prefs.getLong(KEY_STARTED_AT, 0L),
                isSnoozeAlarm = prefs.getBoolean(KEY_IS_SNOOZE, false),
                isSilent = prefs.getBoolean(KEY_IS_SILENT, false),
                resumeCount = prefs.getInt(KEY_RESUME_COUNT, 0)
            )
        } catch (_: Exception) {
            null
        }
    }

    fun write(context: Context, marker: Marker) {
        synchronized(lock) {
            try {
                prefs(context).edit()
                    .putLong(KEY_ALARM_ID, marker.alarmId)
                    .putLong(KEY_STARTED_AT, marker.startedAtMillis)
                    .putBoolean(KEY_IS_SNOOZE, marker.isSnoozeAlarm)
                    .putBoolean(KEY_IS_SILENT, marker.isSilent)
                    .putInt(KEY_RESUME_COUNT, marker.resumeCount)
                    .commit()
            } catch (_: Exception) {
            }
        }
    }

    /** Clears the marker whatever alarm it is for. [by] names the caller in the event log. */
    fun clear(context: Context, by: String) {
        synchronized(lock) { clearLocked(context, by) }
    }

    /**
     * Writes [new] only if the marker on disk is still [expected] (same alarm, start and resume
     * count), in one step. False if it was cleared or replaced meanwhile (stopped, or a newer
     * ring): then nothing is written.
     */
    fun replaceIfUnchanged(context: Context, expected: Marker, new: Marker): Boolean =
        synchronized(lock) {
            if (!isUnchanged(context, expected)) return false
            write(context, new)
            true
        }

    /** Clears the marker only if it is still [expected]; a newer ring's marker is left alone. */
    fun clearIfUnchanged(context: Context, expected: Marker, by: String): Boolean =
        synchronized(lock) {
            if (!isUnchanged(context, expected)) return false
            clearLocked(context, by)
            true
        }

    private fun isUnchanged(context: Context, expected: Marker): Boolean {
        val current = read(context) ?: return false
        return current.alarmId == expected.alarmId &&
                current.startedAtMillis == expected.startedAtMillis &&
                current.resumeCount == expected.resumeCount
    }

    /** Clears the marker only if it is for [alarmId]. */
    fun clearIfFor(context: Context, alarmId: Long, by: String) {
        synchronized(lock) {
            if (read(context)?.alarmId == alarmId) clearLocked(context, by)
        }
    }

    /**
     * A marker that stays on disk can resume a ring that was meant to end, so a failed commit()
     * is retried once and then logged (the in-memory copy is already cleared, so a retry still
     * writes, and RingResume's own checks, such as not_running, are the last line).
     */
    private fun clearLocked(context: Context, by: String) {
        var alarmId: Long? = null
        try {
            val prefs = prefs(context)
            if (!prefs.contains(KEY_ALARM_ID)) return
            alarmId = prefs.getLong(KEY_ALARM_ID, 0L)
            val isCleared = prefs.edit().clear().commit() || prefs.edit().clear().commit()
            if (isCleared) {
                AlarmEventLog.log(context, "RING_MARKER_CLEARED", "id=$alarmId by=$by")
                return
            }
        } catch (_: Exception) {
        }
        try {
            AlarmEventLog.log(context, "RING_MARKER_CLEAR_FAILED", "id=${alarmId ?: "-"} by=$by")
        } catch (_: Exception) {
        }
    }

    private fun prefs(context: Context): SharedPreferences =
        context.createDeviceProtectedStorageContext()
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
