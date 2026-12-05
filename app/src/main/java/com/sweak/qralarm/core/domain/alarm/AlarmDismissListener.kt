package com.sweak.qralarm.core.domain.alarm

/**
 * E-ink fork: told about every dismissal after DismissAlarm finished its own work. Used by the
 * alarms chain to schedule a follow-up ring.
 */
interface AlarmDismissListener {
    /** Told before DismissAlarm changes anything (e.g. to forget the ring in progress). */
    suspend fun onAlarmDismissing(alarmId: Long, reason: DismissAlarm.Reason) {}

    suspend fun onAlarmDismissed(alarmId: Long, reason: DismissAlarm.Reason)
}
