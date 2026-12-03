package com.sweak.qralarm.core.domain.alarm

/**
 * E-ink fork: told about every dismissal after DismissAlarm finished its own work. Used by the
 * alarms chain to schedule a follow-up ring.
 */
interface AlarmDismissListener {
    suspend fun onAlarmDismissed(alarmId: Long, reason: DismissAlarm.Reason)
}
