package com.sweak.qralarm.eink.guard

import android.content.Context
import android.util.Log
import com.sweak.qralarm.core.domain.alarm.Alarm
import com.sweak.qralarm.core.domain.alarm.AlarmScheduler
import com.sweak.qralarm.core.domain.alarm.AlarmsRepository
import com.sweak.qralarm.core.domain.alarm.RescheduleAlarms
import com.sweak.qralarm.eink.diag.AlarmEventLog
import com.sweak.qralarm.eink.ringing.OwedRingRearm
import com.sweak.qralarm.eink.ringing.RingResume
import com.sweak.qralarm.eink.ringing.RunningFlagCheck
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * E-ink fork: makes AlarmManager match what the database says should ring.
 *
 * Hisense force-stops and freezes apps; after the app restarts or thaws, its AlarmManager
 * entries can be gone while the PendingIntents still look alive. For an alarm still ahead, the
 * stored time is re-armed straight at the scheduler level: setAlarmClock on the same
 * PendingIntent replaces the old entry, so re-arming is safe and never duplicates, and no time
 * is recomputed or written. An alarm whose time passed long enough ago that no delivery can still
 * ring it is handled exactly like boot does (RescheduleAlarms.handleMissedAlarm: missed notice,
 * then on to its next occurrence), so a repeating alarm doesn't stay stuck in the past.
 *
 * Each alarm is read and handled under [AlarmScheduleLock], so a concurrent edit, disable,
 * delete or snooze can't be overwritten with a time read before it.
 *
 * Before that, a ring the process died in the middle of is rung again ([RingResume]): its alarm's
 * next time has already moved on, so looking at next times alone would lose it silently. Then,
 * if nothing rings, alarms still owed a re-ring after a takeover are armed ([OwedRingRearm]).
 */
@Singleton
class AlarmReconciler @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val alarmsRepository: AlarmsRepository,
    private val alarmScheduler: AlarmScheduler,
    private val rescheduleAlarms: RescheduleAlarms,
    private val alarmScheduleLock: AlarmScheduleLock,
    private val ringResume: RingResume,
    private val runningFlagCheck: RunningFlagCheck,
    private val owedRingRearm: OwedRingRearm,
    private val clock: Clock
) {
    // One reconcile at a time; a second caller waits for the first to finish, then runs.
    private val mutex = Mutex()

    suspend fun reconcile(reason: String) = mutex.withLock {
        var setCount = 0
        var missedCount = 0
        var skippedCount = 0
        var failedCount = 0

        // A dropped resume resets its alarm's running flag here, before the loop looks at it.
        var resumedAlarmId: Long? = null
        try {
            resumedAlarmId = alarmScheduleLock.withLock {
                ringResume.resumeIfNeeded(isProcessStart = reason == REASON_PROCESS_START)
            }
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            Log.w(TAG, "Couldn't check for a ring to resume", exception)
        }

        // Alarms owed a re-ring whose arming was lost (the process died right after the ring
        // that took them over ended, or that ring's resume was just dropped). Not while a ring
        // is being resumed: its end arms them.
        if (resumedAlarmId == null) {
            try {
                owedRingRearm.armOwedIfIdle(trigger = "reconcile_$reason")
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Log.w(TAG, "Couldn't arm owed re-rings", exception)
            }
        }

        alarmsRepository.getAllAlarms().first().forEach { listedAlarm ->
            // Being resumed: like a ringing alarm, its next registration comes from that ring.
            if (listedAlarm.alarmId == resumedAlarmId) {
                skippedCount++
                return@forEach
            }
            try {
                val outcome = alarmScheduleLock.withLock { reconcileAlarm(listedAlarm.alarmId) }
                when (outcome) {
                    Outcome.SET -> setCount++
                    Outcome.MISSED -> missedCount++
                    Outcome.SKIPPED -> skippedCount++
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                // e.g. SecurityException when exact alarms aren't allowed; try the others:
                Log.w(TAG, "Couldn't reconcile alarm ${listedAlarm.alarmId}", exception)
                AlarmEventLog.log(context, "RECONCILE_ALARM_FAILED") {
                    "id=${listedAlarm.alarmId} error=${exception.javaClass.simpleName}"
                }
                failedCount++
            }
        }

        AlarmEventLog.log(context, "RECONCILE") {
            "reason=$reason set=$setCount missed=$missedCount skipped=$skippedCount " +
                    "failed=$failedCount"
        }
    }

    /** Runs under [AlarmScheduleLock]; reads the alarm fresh so the newest state wins. */
    private suspend fun reconcileAlarm(alarmId: Long): Outcome {
        val alarm = alarmsRepository.getAlarm(alarmId = alarmId) ?: return Outcome.SKIPPED

        // Ringing right now: its next registration comes from dismiss/snooze. A running flag
        // that outlived its ring is cleared, and the alarm reconciled like any other:
        if (runningFlagCheck.isReallyRunning(alarm, by = "reconcile")) return Outcome.SKIPPED

        // A snooze shares the alarm's PendingIntent, so a snoozed alarm is only ever handled at
        // its snooze time, never at its regular time:
        val isSnoozed = alarm.snoozeConfig.isAlarmSnoozed
        val ringTime = when {
            isSnoozed -> alarm.snoozeConfig.nextSnoozedAlarmTimeInMillis ?: return Outcome.SKIPPED
            alarm.isAlarmEnabled -> alarm.nextAlarmTimeInMillis
            else -> return Outcome.SKIPPED
        }
        val now = clock.millis()

        return when {
            ringTime > now + NEAR_NOW_MARGIN_MILLIS -> {
                rearm(alarm, ringTime, isSnoozed, now)
                Outcome.SET
            }

            ringTime < now - LATE_DELIVERY_WINDOW_MILLIS -> {
                rescheduleAlarms.handleMissedAlarm(alarm = alarm)
                Outcome.MISSED
            }

            // Near now, or recently passed: a delivery may be on its way (and may still ring).
            else -> Outcome.SKIPPED
        }
    }

    private fun rearm(alarm: Alarm, ringTime: Long, isSnoozed: Boolean, now: Long) {
        alarmScheduler.setAlarm(
            alarmId = alarm.alarmId,
            alarmTimeInMillis = ringTime,
            isSnoozeAlarm = isSnoozed
        )
        if (isSnoozed) return

        // SetAlarm also schedules the "upcoming alarm" notification 2 hours before (a second,
        // separate AlarmManager entry). Same PendingIntent again, so this replaces, never adds.
        // Inside the 2-hour window SetAlarm posts the notification directly instead; that's not
        // a registration, so it's left alone here.
        val upcomingNotificationTime = ringTime - UPCOMING_NOTIFICATION_LEAD_MILLIS
        if (upcomingNotificationTime > now) {
            alarmScheduler.scheduleUpcomingAlarmNotification(
                alarmId = alarm.alarmId,
                upcomingAlarmNotificationTimeInMillis = upcomingNotificationTime
            )
        }
    }

    private enum class Outcome { SET, MISSED, SKIPPED }

    companion object {
        const val REASON_PROCESS_START = "process_start"
        private const val TAG = "AlarmReconciler"

        // Closer than this to now, a delivery may already be on its way: don't race it.
        private const val NEAR_NOW_MARGIN_MILLIS = 60_000L

        // The validator's late limit plus a margin; see DeliveryTiming.
        private const val LATE_DELIVERY_WINDOW_MILLIS = DeliveryTiming.RECONCILE_LATE_WINDOW_MS

        private const val UPCOMING_NOTIFICATION_LEAD_MILLIS = 2 * 60 * 60 * 1000L
    }
}
