package com.sweak.qralarm.core.domain.alarm

import android.content.Context
import com.sweak.qralarm.eink.ringing.RingInProgressMarker
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

class StopAlarmRinging @Inject constructor(
    private val alarmsRepository: AlarmsRepository,
    private val alarmScheduler: AlarmScheduler,
    // E-ink fork: crash-safe "ring in progress" marker (eink/ringing/RingInProgressMarker.kt):
    @param:ApplicationContext private val context: Context
) {
    suspend operator fun invoke(alarmId: Long) {
        // E-ink fork: forgotten first, so a process death mid-stop can never resume this ring
        // (only this alarm's marker: another alarm may have taken over the ring meanwhile):
        RingInProgressMarker.clearIfFor(context, alarmId, by = "stop")
        alarmsRepository.setAlarmRunning(alarmId = alarmId, running = false)
        alarmScheduler.stopRinging(alarmId = alarmId)
    }
}
