package com.sweak.qralarm.eink.guard

import com.sweak.qralarm.core.domain.alarm.Alarm

/**
 * E-ink fork: the timing rules for a delivered alarm, in one place. AlarmDeliveryValidator decides
 * with them; AlarmReconciler, MissedAlarmNotifier and EarlyDeliveryRearm must agree with it.
 */
object DeliveryTiming {
    /** A delivery up to this late still rings. */
    const val LATE_TOLERANCE_MS = 10 * 60 * 1000L

    /** A delivery up to this early still rings (after waiting for the alarm time). */
    const val EARLY_TOLERANCE_MS = 5 * 1000L

    /**
     * Margin above [LATE_TOLERANCE_MS]: a thaw right after the alarm time starts the process
     * together with a delivery, so a late ring is never turned into "missed" by the reconciler.
     */
    const val RECONCILE_LATE_WINDOW_MS = LATE_TOLERANCE_MS + 60 * 1000L

    /** The scheduled time a delivery is judged against: snooze time if a snooze alarm, else next time. */
    fun scheduledTimeInMillis(alarm: Alarm, isSnoozeAlarm: Boolean?): Long? = when (isSnoozeAlarm) {
        true -> alarm.snoozeConfig.nextSnoozedAlarmTimeInMillis
        else -> alarm.nextAlarmTimeInMillis
    }
}
