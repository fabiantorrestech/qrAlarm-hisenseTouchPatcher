package com.sweak.qralarm.eink.ringing

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.sweak.qralarm.alarm.service.AlarmService
import com.sweak.qralarm.alarm.service.AlarmServiceRingingState
import com.sweak.qralarm.app.activity.MainActivity
import com.sweak.qralarm.core.domain.alarm.Alarm
import com.sweak.qralarm.core.domain.alarm.AlarmDismissListener
import com.sweak.qralarm.core.domain.alarm.AlarmsRepository
import com.sweak.qralarm.core.domain.alarm.DismissAlarm
import com.sweak.qralarm.eink.diag.AlarmEventLog
import com.sweak.qralarm.eink.diag.DiagStorage
import com.sweak.qralarm.eink.diag.SilentTestMode
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * E-ink fork: rings an alarm again if the process died while it was ringing (Hisense cleaner,
 * crash, app update). See [RingInProgressMarker] for the marker itself.
 *
 * - [resumeIfNeeded]: called by AlarmReconciler, under AlarmScheduleLock, on process start and
 *   from the 15-minute health check. Decides, bumps the resume count and starts AlarmService.
 * - [shouldResumeNow] / [onRingStarted]: AlarmService's side, right before and after a ring begins.
 *
 * A resumed ring goes through AlarmService like a real delivery (StartAlarmRinging included, which
 * is idempotent for a ring that already started), only without the on-time check, so stopping,
 * snoozing and the alarms chain work exactly as for the original ring.
 */
@Singleton
class RingResume @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val alarmsRepository: AlarmsRepository,
    private val alarmServiceRingingState: AlarmServiceRingingState,
    private val silentTestMode: SilentTestMode,
    private val clock: Clock
) {
    // When this process last asked AlarmService to resume a ring (elapsedRealtime), or null:
    @Volatile
    private var lastResumeRequestElapsed: Long? = null

    /**
     * Runs under AlarmScheduleLock. [isProcessStart] is false for the health check, which only
     * matters for not asking twice: a health check right after this process resumed a ring (the
     * worker itself can be what started the process) waits for that ring instead.
     */
    suspend fun resumeIfNeeded(isProcessStart: Boolean) {
        val marker = RingInProgressMarker.read(context) ?: return

        // Something rings in this process: the marker is that ring's (each ring start rewrites
        // it), or about to be replaced by it.
        if (alarmServiceRingingState.isAnyAlarmRinging) return

        val lastRequest = lastResumeRequestElapsed
        if (!isProcessStart && lastRequest != null &&
            SystemClock.elapsedRealtime() - lastRequest < RECENT_RESUME_REQUEST_MILLIS
        ) {
            return
        }

        val alarm = alarmsRepository.getAlarm(alarmId = marker.alarmId)
        val dropReason = dropReason(marker, alarm)
        if (dropReason != null) {
            RingInProgressMarker.clear(context, by = "resume_dropped")
            AlarmEventLog.log(context, "RING_RESUME_DROPPED") {
                "id=${marker.alarmId} reason=$dropReason since=${DiagStorage.isoLocal(marker.startedAtMillis)} " +
                        "resumes=${marker.resumeCount}"
            }
            return
        }

        val resumes = marker.resumeCount + 1
        RingInProgressMarker.write(context, marker.copy(resumeCount = resumes))
        lastResumeRequestElapsed = SystemClock.elapsedRealtime()

        val via = startResumedRing(marker)
        AlarmEventLog.log(context, "RING_RESUMED") {
            "id=${marker.alarmId} since=${DiagStorage.isoLocal(marker.startedAtMillis)} resumes=$resumes " +
                    "isSnooze=${marker.isSnoozeAlarm} silent=${marker.isSilent} " +
                    "trigger=${if (isProcessStart) "process_start" else "health_check"} via=$via"
        }
    }

    private fun dropReason(marker: RingInProgressMarker.Marker, alarm: Alarm?): String? {
        if (alarm == null) return "alarm_gone"
        if (marker.resumeCount >= MAX_RESUMES) return "max_resumes"
        if (abs(clock.millis() - marker.startedAtMillis) > MAX_RING_AGE_MILLIS) return "too_old"
        // Every stop goes through StopAlarmRinging, which clears this first (MainViewModel also
        // resets it once nothing rings and the app is opened):
        if (!alarm.isAlarmRunning) return "not_running"
        // Snoozed or chained after this ring started: that ring takes over.
        val snoozeTime = alarm.snoozeConfig.nextSnoozedAlarmTimeInMillis
        if (alarm.snoozeConfig.isAlarmSnoozed && snoozeTime != null &&
            snoozeTime > marker.startedAtMillis
        ) {
            return "snoozed"
        }
        // A ringing Once alarm is already disabled by ring start, so only a repeating one shows a
        // disable by the user:
        if (alarm.repeatingMode is Alarm.RepeatingMode.Days && !alarm.isAlarmEnabled) {
            return "disabled"
        }
        return null
    }

    /**
     * Starts AlarmService directly. Android 12+ can refuse that from the background (no battery
     * optimization exemption); then an exact alarm clock a second from now starts it instead,
     * which is always allowed to start a foreground service. Its PendingIntent has its own request
     * code, so the alarm's own registration is left alone.
     */
    private fun startResumedRing(marker: RingInProgressMarker.Marker): String {
        val intent = Intent(context, AlarmService::class.java).apply {
            putExtra(AlarmService.EXTRA_ALARM_ID, marker.alarmId)
            putExtra(AlarmService.EXTRA_IS_SNOOZE_ALARM, marker.isSnoozeAlarm)
            putExtra(EXTRA_IS_RESUME, true)
        }

        try {
            ContextCompat.startForegroundService(context, intent)
            return "direct"
        } catch (_: Exception) {
        }

        return try {
            val alarmManager = context.getSystemService(AlarmManager::class.java)
            val servicePendingIntent = PendingIntent.getForegroundService(
                context,
                RESUME_REQUEST_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val showPendingIntent = PendingIntent.getActivity(
                context,
                RESUME_REQUEST_CODE,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            alarmManager.setAlarmClock(
                AlarmManager.AlarmClockInfo(clock.millis() + FALLBACK_DELAY_MILLIS, showPendingIntent),
                servicePendingIntent
            )
            "alarm_clock"
        } catch (_: Exception) {
            // The next health check tries again (the resume count still bounds it).
            "failed"
        }
    }

    /**
     * AlarmService, main thread, right before a resumed ring would begin (no suspension point in
     * between). False if it must not ring: another ring is on, or the marker was cleared or
     * replaced since the resume was asked for (stopped or dismissed meanwhile).
     */
    fun shouldResumeNow(alarm: Alarm?, isAnotherRingActive: Boolean): Boolean {
        val marker = RingInProgressMarker.read(context)
        val skipReason = when {
            alarm == null -> "alarm_gone"
            isAnotherRingActive -> "already_ringing"
            marker == null || marker.alarmId != alarm.alarmId -> "marker_gone"
            else -> null
        }
        if (skipReason != null) {
            AlarmEventLog.log(context, "RING_RESUME_SKIPPED", "id=${alarm?.alarmId ?: "-"} reason=$skipReason")
            return false
        }
        // A ring that was silent stays silent, even if the silent test window ended meanwhile:
        if (marker?.isSilent == true) silentTestMode.forceSilentNextRing(alarmId = alarm!!.alarmId)
        return true
    }

    /** AlarmService, right after a ring began: writes the marker (a resumed ring keeps its own). */
    fun onRingStarted(alarmId: Long, isSnoozeAlarm: Boolean?, isSilent: Boolean, isResume: Boolean) {
        if (isResume) return
        RingInProgressMarker.write(
            context,
            RingInProgressMarker.Marker(
                alarmId = alarmId,
                startedAtMillis = clock.millis(),
                isSnoozeAlarm = isSnoozeAlarm == true,
                isSilent = isSilent,
                resumeCount = 0
            )
        )
    }

    companion object {
        const val EXTRA_IS_RESUME = "com.sweak.qralarm.eink.EXTRA_IS_RESUME"

        fun isResumeIntent(intent: Intent): Boolean = intent.getBooleanExtra(EXTRA_IS_RESUME, false)

        private const val MAX_RESUMES = 3
        private const val MAX_RING_AGE_MILLIS = 30 * 60_000L
        private const val RECENT_RESUME_REQUEST_MILLIS = 2 * 60_000L
        private const val FALLBACK_DELAY_MILLIS = 1_000L

        // Alarm ids are positive, so this never matches an alarm's own PendingIntent:
        private const val RESUME_REQUEST_CODE = -0x52455355 // "RESU"
    }
}

/** Forgets the ring in progress before a dismissal changes anything, so it can't come back. */
class RingResumeDismissListener @Inject constructor(
    @param:ApplicationContext private val context: Context
) : AlarmDismissListener {
    override suspend fun onAlarmDismissing(alarmId: Long, reason: DismissAlarm.Reason) {
        RingInProgressMarker.clearIfFor(context, alarmId, by = "dismiss_${reason.name}")
    }

    override suspend fun onAlarmDismissed(alarmId: Long, reason: DismissAlarm.Reason) {}
}

@Module
@InstallIn(SingletonComponent::class)
abstract class RingResumeModule {
    @Binds
    @IntoSet
    abstract fun bindRingResumeDismissListener(listener: RingResumeDismissListener): AlarmDismissListener
}
