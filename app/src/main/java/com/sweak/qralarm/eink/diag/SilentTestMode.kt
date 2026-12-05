package com.sweak.qralarm.eink.diag

import android.content.Context
import com.sweak.qralarm.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/**
 * E-ink fork: silent test mode. Alarms still ring for real (service, alarm screen, guards), but
 * play no sound, don't vibrate and leave volume, ringer mode and Do Not Disturb alone.
 *
 * - Debug build (the "twin"): always on.
 * - Release build: on until a time set with [setSilentFor] (`adb shell content call --uri
 *   content://<appId>.diag --method silent_test --arg <minutes>`).
 *
 * Reads are synchronous SharedPreferences in device-protected storage, so a process cold-started
 * by an alarm (also during Direct Boot) knows the answer before it starts ringing.
 *
 * The preference methods hold no state: outside Hilt, `SilentTestMode(context)` works too. Only
 * [currentRing] needs the Hilt singleton.
 */
@Singleton
class SilentTestMode @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    /**
     * The ring in progress that is silent. [untilMillis] is null for the twin build, and for a
     * release ring kept silent after the window ended (resumed or inherited).
     */
    data class RingSilence(val alarmId: Long, val untilMillis: Long?)

    private val _currentRing = MutableStateFlow<RingSilence?>(null)
    val currentRing: StateFlow<RingSilence?> = _currentRing.asStateFlow()

    // Set right before a resumed ring begins whose first part was silent; used up by the next
    // beginRing, whichever alarm it is for (only a matching one is silenced).
    @Volatile
    private var forcedSilentAlarmId: Long? = null

    fun isActive(): Boolean = BuildConfig.DEBUG || activeUntilMillis() != null

    /** End of the release build's silent window, or null when it isn't active. */
    fun activeUntilMillis(): Long? {
        val until = try {
            DiagStorage.prefs(context).getLong(KEY_SILENT_UNTIL, 0L)
        } catch (_: Exception) {
            // Unreadable: ring normally rather than silence a real alarm.
            0L
        }
        val remainingMillis = until - System.currentTimeMillis()
        if (remainingMillis <= 0L) return null

        // The cap is enforced on read too: after the clock jumped backward, a window could
        // otherwise last far longer than 12 h and silence a real alarm.
        if (remainingMillis > MAX_MINUTES * 60_000L) {
            try {
                DiagStorage.prefs(context).edit().remove(KEY_SILENT_UNTIL).commit()
            } catch (_: Exception) {
            }
            return null
        }
        return until
    }

    /** Silent for [minutes] (clamped to 0..720) from now; 0 turns it off. Returns the end, or 0. */
    fun setSilentFor(minutes: Int): Long {
        val clampedMinutes = minutes.coerceIn(0, MAX_MINUTES)
        val until = if (clampedMinutes == 0) {
            0L
        } else {
            System.currentTimeMillis() + clampedMinutes * 60_000L
        }
        DiagStorage.prefs(context).edit().apply {
            if (until == 0L) remove(KEY_SILENT_UNTIL) else putLong(KEY_SILENT_UNTIL, until)
        }.commit()
        return until
    }

    /**
     * Decides once, when a ring starts, whether it is silent; the answer holds for the whole ring
     * even if the window ends meanwhile.
     */
    fun beginRing(alarmId: Long): Boolean {
        val isForcedSilent = forcedSilentAlarmId == alarmId
        forcedSilentAlarmId = null
        val untilMillis = if (BuildConfig.DEBUG) null else activeUntilMillis()
        val isSilent = BuildConfig.DEBUG || untilMillis != null || isForcedSilent
        _currentRing.value = if (isSilent) RingSilence(alarmId, untilMillis) else null
        return isSilent
    }

    /**
     * A resumed ring of [alarmId] stays silent like its first part (see RingResume), and so does
     * a snooze or chain re-ring of a silent ring ([inheritSilenceIfContinuation]).
     */
    fun forceSilentNextRing(alarmId: Long) {
        forcedSilentAlarmId = alarmId
    }

    fun endRing(alarmId: Long) {
        _currentRing.update { if (it?.alarmId == alarmId) null else it }
    }

    /*
     * Silence inherited by a continuation: a snooze re-ring, or a chain re-ring (scheduled as a
     * snooze), is silent if the ring it continues was. Otherwise a snooze or chain started inside
     * a release build's silent window would make sound once the window ended. Kept per alarm in
     * device-protected storage, like the silent window, so a cold-started process knows it too.
     * The value is when the silent ring began: a flag older than [MAX_INHERITED_SILENCE_AGE_MILLIS]
     * is ignored, so one left behind by a failed write can't silence a real alarm on a later day.
     */

    /**
     * Right after a ring of [alarmId] began: remembers whether it was silent, for the ring that
     * continues it. Every ring rewrites it, so a fresh ring on a later day decides on its own and
     * its own snoozes follow that decision.
     */
    fun rememberRingSilence(alarmId: Long, isSilent: Boolean) {
        val isWritten = try {
            DiagStorage.prefs(context).edit().apply {
                if (isSilent) putLong(inheritedSilenceKey(alarmId), System.currentTimeMillis())
                else remove(inheritedSilenceKey(alarmId))
            }.commit()
        } catch (_: Exception) {
            false
        }
        if (!isWritten) logFlagWriteFailed(alarmId, if (isSilent) "remember" else "clear")
    }

    /**
     * Right before a snooze or chain re-ring of [alarmId] begins: if the ring it continues was
     * silent, this one is too (used up by the next [beginRing]). Never suspends, so nothing runs
     * between this and the ring beginning. True if silence was inherited.
     */
    fun inheritSilenceIfContinuation(alarmId: Long, isSnoozeAlarm: Boolean?): Boolean {
        if (isSnoozeAlarm != true) return false
        val silentRingStartedAt = try {
            DiagStorage.prefs(context).getLong(inheritedSilenceKey(alarmId), 0L)
        } catch (_: Exception) {
            0L
        }
        if (silentRingStartedAt == 0L) return false

        // Too old (or from the future, after a clock jump): left behind, not this sequence's.
        val ageMillis = System.currentTimeMillis() - silentRingStartedAt
        if (ageMillis !in 0L..MAX_INHERITED_SILENCE_AGE_MILLIS) {
            AlarmEventLog.log(context, "RING_SILENT_INHERIT_STALE", "id=$alarmId ageMinutes=${ageMillis / 60_000L}")
            forgetRingSilence(alarmId)
            return false
        }

        forceSilentNextRing(alarmId)
        AlarmEventLog.log(context, "RING_SILENT_INHERITED", "id=$alarmId")
        return true
    }

    /**
     * True if the last ring of [alarmId] was silent and a continuation would still inherit that
     * (the flag is fresh enough). Only reads; RingTakeover keeps the answer for the re-ring of a
     * taken-over alarm.
     */
    fun isRingSilenceRemembered(alarmId: Long): Boolean {
        val silentRingStartedAt = try {
            DiagStorage.prefs(context).getLong(inheritedSilenceKey(alarmId), 0L)
        } catch (_: Exception) {
            0L
        }
        if (silentRingStartedAt == 0L) return false
        return System.currentTimeMillis() - silentRingStartedAt in 0L..MAX_INHERITED_SILENCE_AGE_MILLIS
    }

    /** The alarm was dismissed for good, or its chain or snoozes ended: nothing to inherit. */
    fun forgetRingSilence(alarmId: Long) {
        val isWritten = try {
            DiagStorage.prefs(context).edit().remove(inheritedSilenceKey(alarmId)).commit()
        } catch (_: Exception) {
            false
        }
        if (!isWritten) logFlagWriteFailed(alarmId, "forget")
    }

    private fun logFlagWriteFailed(alarmId: Long, operation: String) {
        try {
            AlarmEventLog.log(context, "SILENT_FLAG_WRITE_FAILED", "id=$alarmId op=$operation")
        } catch (_: Exception) {
        }
    }

    private fun inheritedSilenceKey(alarmId: Long) = "$KEY_INHERITED_SILENCE_PREFIX$alarmId"

    companion object {
        private const val KEY_SILENT_UNTIL = "silentUntilMillis"
        private const val KEY_INHERITED_SILENCE_PREFIX = "inheritedSilenceSince_"
        const val MAX_MINUTES = 12 * 60

        // The longest silent window (12 h) plus the alarms chain's 3 h stale bound:
        private const val MAX_INHERITED_SILENCE_AGE_MILLIS = (MAX_MINUTES + 3 * 60) * 60_000L
    }
}
