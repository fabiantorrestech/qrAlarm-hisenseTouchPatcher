package com.sweak.qralarm.eink.diag

import com.sweak.qralarm.core.domain.alarm.Alarm

/** E-ink fork: event log details that take more than a line to put together. */
internal object DiagText {

    /** A delivery of [alarmId] to the ringing service, with how late it came (negative = early). */
    fun delivery(alarmId: Long, alarm: Alarm?, isSnoozeAlarm: Boolean?, verdict: Any): String {
        val scheduledMillis = when (isSnoozeAlarm) {
            true -> alarm?.snoozeConfig?.nextSnoozedAlarmTimeInMillis
            else -> alarm?.nextAlarmTimeInMillis
        }
        val launchDelay = scheduledMillis?.let { "${System.currentTimeMillis() - it}ms" } ?: "-"

        val missing = if (alarm == null) " alarm=missing" else ""

        return "id=$alarmId isSnooze=$isSnoozeAlarm verdict=$verdict " +
                "scheduled=${DiagStorage.isoLocal(scheduledMillis)} launchDelay=$launchDelay$missing"
    }
}
