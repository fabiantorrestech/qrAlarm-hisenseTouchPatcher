package com.sweak.qralarm.core.domain.alarm

import com.sweak.qralarm.eink.guard.AlarmScheduleLock
import javax.inject.Inject

class DeleteAlarm @Inject constructor(
    private val alarmsRepository: AlarmsRepository,
    private val codesRepository: CodesRepository,
    private val alarmScheduler: AlarmScheduler,
    private val alarmRingtoneStorage: AlarmRingtoneStorage,
    private val alarmScheduleLock: AlarmScheduleLock
) {
    // E-ink fork: serialized with AlarmReconciler, see eink/guard/AlarmScheduleLock.kt:
    suspend operator fun invoke(alarmId: Long) = alarmScheduleLock.withLock { deleteAlarmLocked(alarmId) }

    private suspend fun deleteAlarmLocked(alarmId: Long) {
        alarmScheduler.cancelAlarm(alarmId = alarmId)
        alarmsRepository.deleteAlarm(alarmId = alarmId)
        alarmRingtoneStorage.deleteForAlarm(alarmId = alarmId)
        codesRepository.cleanupUnreferencedCodes()
    }
}
