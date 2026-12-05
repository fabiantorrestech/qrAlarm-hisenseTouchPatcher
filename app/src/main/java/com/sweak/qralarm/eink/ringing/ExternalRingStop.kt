package com.sweak.qralarm.eink.ringing

import com.sweak.qralarm.core.domain.alarm.StopAlarmRinging
import javax.inject.Inject

/**
 * E-ink fork: stops a ring from outside its alarm screen (hands-free disarm, a remote stop from
 * the paired device). The order matters: the guards are released first, so closing the alarm
 * screen isn't undone, then any open alarm screen is told to close, then the ring itself stops.
 */
class ExternalRingStop @Inject constructor(
    private val ringingGuard: EInkRingingGuard,
    private val stopAlarmRinging: StopAlarmRinging
) {
    suspend operator fun invoke(alarmId: Long) {
        ringingGuard.stopFor(alarmId)
        ringingGuard.signalExternalStop(alarmId)
        stopAlarmRinging(alarmId = alarmId)
    }
}
