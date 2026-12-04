package com.sweak.qralarm.eink.guard

import android.content.Context
import android.util.Log
import com.sweak.qralarm.core.domain.alarm.Alarm
import com.sweak.qralarm.core.domain.alarm.AlarmScheduler
import com.sweak.qralarm.core.domain.alarm.AlarmsRepository
import com.sweak.qralarm.eink.diag.AlarmEventLog
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * E-ink fork: re-arms every alarm the database says should ring, straight at the scheduler level.
 *
 * Hisense force-stops and freezes apps; after the app restarts or thaws, its AlarmManager
 * entries can be gone while the PendingIntents still look alive. Calling setAlarmClock again on
 * the same PendingIntent replaces the old entry, so re-arming is safe and never duplicates.
 *
 * Read-only towards alarm data: it never writes the database and never recomputes times (that
 * is the SetAlarm use case's job). Times are taken exactly as stored.
 */
@Singleton
class AlarmReconciler @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val alarmsRepository: AlarmsRepository,
    private val alarmScheduler: AlarmScheduler,
    private val clock: Clock
) {
    // One reconcile at a time; a second caller waits for the first to finish, then runs.
    private val mutex = Mutex()

    suspend fun reconcile(reason: String) = mutex.withLock {
        var setCount = 0
        var skippedCount = 0
        var failedCount = 0

        alarmsRepository.getAllAlarms().first().forEach { listedAlarm ->
            // Re-read right before arming, so a change made since the list was read wins:
            val alarm = alarmsRepository.getAlarm(alarmId = listedAlarm.alarmId)
            if (alarm == null) {
                skippedCount++
                return@forEach
            }

            try {
                if (rearm(alarm)) setCount++ else skippedCount++
            } catch (exception: Exception) {
                // e.g. SecurityException when exact alarms aren't allowed; try the others:
                Log.w(TAG, "Couldn't re-arm alarm ${alarm.alarmId}", exception)
                failedCount++
            }
        }

        AlarmEventLog.log(context, "RECONCILE") {
            "reason=$reason set=$setCount skipped=$skippedCount failed=$failedCount"
        }
    }

    /** Re-arms [alarm] if it should ring later; returns whether it did. */
    private fun rearm(alarm: Alarm): Boolean {
        // Ringing right now: its next registration comes from dismiss/snooze.
        if (alarm.isAlarmRunning) return false

        val now = clock.millis()

        if (alarm.snoozeConfig.isAlarmSnoozed) {
            // A snooze shares the alarm's PendingIntent, so never arm the regular time over it.
            val snoozeTime = alarm.snoozeConfig.nextSnoozedAlarmTimeInMillis ?: return false
            if (!isSafelyInTheFuture(snoozeTime, now)) return false

            alarmScheduler.setAlarm(
                alarmId = alarm.alarmId,
                alarmTimeInMillis = snoozeTime,
                isSnoozeAlarm = true
            )
            return true
        }

        if (!alarm.isAlarmEnabled) return false

        val alarmTime = alarm.nextAlarmTimeInMillis
        if (!isSafelyInTheFuture(alarmTime, now)) return false

        alarmScheduler.setAlarm(
            alarmId = alarm.alarmId,
            alarmTimeInMillis = alarmTime,
            isSnoozeAlarm = false
        )

        // SetAlarm also schedules the "upcoming alarm" notification 2 hours before (a second,
        // separate AlarmManager entry). Same PendingIntent again, so this replaces, never adds.
        // Inside the 2-hour window SetAlarm posts the notification directly instead; that's not
        // a registration, so it's left alone here.
        val upcomingNotificationTime = alarmTime - UPCOMING_NOTIFICATION_LEAD_MILLIS
        if (upcomingNotificationTime > now) {
            alarmScheduler.scheduleUpcomingAlarmNotification(
                alarmId = alarm.alarmId,
                upcomingAlarmNotificationTimeInMillis = upcomingNotificationTime
            )
        }
        return true
    }

    /** Past times, and times so close that a delivery may be on its way, are left alone. */
    private fun isSafelyInTheFuture(timeInMillis: Long, now: Long): Boolean =
        timeInMillis > now + DELIVERY_RACE_MARGIN_MILLIS

    private companion object {
        const val TAG = "AlarmReconciler"
        const val DELIVERY_RACE_MARGIN_MILLIS = 60_000L
        const val UPCOMING_NOTIFICATION_LEAD_MILLIS = 2 * 60 * 60 * 1000L
    }
}
