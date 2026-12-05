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
    /** The ring in progress that is silent. [untilMillis] is null for the twin build. */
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

    /** A resumed ring of [alarmId] stays silent like its first part (see RingResume). */
    fun forceSilentNextRing(alarmId: Long) {
        forcedSilentAlarmId = alarmId
    }

    fun endRing(alarmId: Long) {
        _currentRing.update { if (it?.alarmId == alarmId) null else it }
    }

    companion object {
        private const val KEY_SILENT_UNTIL = "silentUntilMillis"
        const val MAX_MINUTES = 12 * 60
    }
}
