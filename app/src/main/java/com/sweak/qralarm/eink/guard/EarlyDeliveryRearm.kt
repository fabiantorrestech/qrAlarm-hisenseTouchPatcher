package com.sweak.qralarm.eink.guard

import android.content.Context
import com.sweak.qralarm.core.domain.alarm.Alarm
import com.sweak.qralarm.core.domain.alarm.AlarmScheduler
import com.sweak.qralarm.core.domain.alarm.AlarmsRepository
import com.sweak.qralarm.eink.diag.AlarmEventLog
import com.sweak.qralarm.eink.diag.DiagStorage
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import java.time.Clock
import javax.inject.Inject

/**
 * E-ink fork: a delivery that comes more than a few seconds before its alarm's time (a clock
 * change, a stale PendingIntent, an exact alarm fired early) is stopped by AlarmDeliveryValidator.
 * Upstream then took its regular stop path (HandleEarlyStoppedAlarm), which moves the alarm on as
 * if it had rung: a Once alarm was disabled and never rang at its real time, a snoozed alarm lost
 * its snooze.
 *
 * The delivery has used up the alarm's AlarmManager entry, so this arms it again for the time the
 * database holds (snooze time if snoozed, else its next time), under [AlarmScheduleLock], and
 * changes nothing else: no ring, no disable, no advance. The "upcoming alarm" notification is a
 * separate entry the delivery didn't use, so it is left as it is.
 */
class EarlyDeliveryRearm @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val alarmsRepository: AlarmsRepository,
    private val alarmScheduler: AlarmScheduler,
    private val alarmScheduleLock: AlarmScheduleLock,
    private val clock: Clock
) {
    /**
     * For a delivery of [alarm] that the validator didn't let ring. Returns false when the delivery
     * isn't early (late, or no time to compare), so the service's regular stop path handles it.
     * Returns true when it was early and has been handled here.
     */
    suspend fun rearmIfEarly(alarm: Alarm, isSnoozeAlarm: Boolean?): Boolean {
        // The same scheduled time the validator checked:
        val scheduledMillis = when (isSnoozeAlarm) {
            true -> alarm.snoozeConfig.nextSnoozedAlarmTimeInMillis
            else -> alarm.nextAlarmTimeInMillis
        } ?: return false
        val earlyMillis = scheduledMillis - clock.millis()

        // A stopped delivery whose time isn't still ahead came too late, not too early:
        if (earlyMillis <= 0) return false

        val result = alarmScheduleLock.withLock { rearmLocked(alarm.alarmId) }

        AlarmEventLog.log(context, "DELIVERY_EARLY_REARMED") {
            "id=${alarm.alarmId} isSnooze=$isSnoozeAlarm " +
                    "scheduled=${DiagStorage.isoLocal(scheduledMillis)} early=${earlyMillis}ms $result"
        }
        return true
    }

    /** Runs under [AlarmScheduleLock]; reads the alarm fresh so the newest state wins. */
    private suspend fun rearmLocked(alarmId: Long): String {
        val alarm = alarmsRepository.getAlarm(alarmId = alarmId) ?: return "result=alarm_gone"

        // A snooze shares the alarm's PendingIntent, so a snoozed alarm is armed at its snooze time:
        val isSnoozed = alarm.snoozeConfig.isAlarmSnoozed
        val ringTime = when {
            isSnoozed -> alarm.snoozeConfig.nextSnoozedAlarmTimeInMillis
            alarm.isAlarmEnabled -> alarm.nextAlarmTimeInMillis
            else -> null
        } ?: return "result=nothing_to_arm"

        return try {
            // A time already passed (only if the alarm changed meanwhile) fires at once, and the
            // validator then decides whether it still rings:
            alarmScheduler.setAlarm(
                alarmId = alarmId,
                alarmTimeInMillis = ringTime,
                isSnoozeAlarm = isSnoozed
            )
            "result=rearmed at=${DiagStorage.isoLocal(ringTime)} snooze=$isSnoozed"
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            // e.g. SecurityException when exact alarms aren't allowed. The alarm is left as it
            // is; the guard's health check re-arms it later.
            "result=failed error=$exception"
        }
    }
}
