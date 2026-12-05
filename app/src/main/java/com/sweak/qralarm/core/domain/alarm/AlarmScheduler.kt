package com.sweak.qralarm.core.domain.alarm

interface AlarmScheduler {
    fun setAlarm(alarmId: Long, alarmTimeInMillis: Long, isSnoozeAlarm: Boolean)

    // E-ink fork: the alarm whose ring to stop; a ring of another alarm is left alone:
    fun stopRinging(alarmId: Long)

    fun cancelAlarm(alarmId: Long)

    fun scheduleUpcomingAlarmNotification(
        alarmId: Long,
        upcomingAlarmNotificationTimeInMillis: Long
    )

    fun cancelUpcomingAlarmNotification(alarmId: Long)

    fun canScheduleExactAlarms(): Boolean

    fun canUseFullScreenIntent(): Boolean
}
