package com.sweak.qralarm.core.domain.alarm

import com.sweak.qralarm.eink.guard.AlarmScheduleLock
import javax.inject.Inject

class DisableAlarm @Inject constructor(
    private val alarmScheduler: AlarmScheduler,
    private val alarmsRepository: AlarmsRepository,
    private val alarmScheduleLock: AlarmScheduleLock
) {
    // E-ink fork: serialized with AlarmReconciler, see eink/guard/AlarmScheduleLock.kt:
    suspend operator fun invoke(alarmId: Long) = alarmScheduleLock.withLock { disableAlarmLocked(alarmId) }

    private suspend fun disableAlarmLocked(alarmId: Long) {
        val alarm = alarmsRepository.getAlarm(alarmId = alarmId)

        alarmScheduler.cancelAlarm(alarmId = alarmId)

        if (alarm?.isAlarmEnabled == true) {
            alarmsRepository.setAlarmEnabled(
                alarmId = alarmId,
                enabled = false
            )
        }

        if (alarm?.snoozeConfig?.isAlarmSnoozed == true) {
            alarmsRepository.setAlarmSnoozed(
                alarmId = alarmId,
                snoozed = false
            )
        }
    }
}
