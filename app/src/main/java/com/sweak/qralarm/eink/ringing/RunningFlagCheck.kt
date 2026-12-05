package com.sweak.qralarm.eink.ringing

import android.content.Context
import com.sweak.qralarm.core.domain.alarm.Alarm
import com.sweak.qralarm.core.domain.alarm.AlarmsRepository
import com.sweak.qralarm.eink.diag.AlarmEventLog
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * E-ink fork: an alarm's `isAlarmRunning` flag can outlive its ring: a kill between DismissAlarm
 * and StopAlarmRinging, or inside StopAlarmRinging, or a ring another alarm took over before that
 * was handled. Code that leaves a running alarm alone (the reconciler, sync) would then never
 * re-arm it.
 *
 * The flag counts only while that alarm is the one ringing in this process
 * ([EInkRingingGuard.ringingAlarm]) or its ring is about to be resumed
 * ([RingResume.isResumePending]). Otherwise it is cleared here (`RUNNING_FLAG_CLEARED`).
 */
class RunningFlagCheck @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val alarmsRepository: AlarmsRepository,
    private val ringingGuard: EInkRingingGuard,
    private val ringResume: RingResume
) {
    /**
     * True if [alarm] really rings (or is about to resume). False if it isn't flagged running, or
     * the flag was stale and has just been cleared; the caller then handles it as not running.
     */
    suspend fun isReallyRunning(alarm: Alarm, by: String): Boolean {
        if (!alarm.isAlarmRunning) return false
        val alarmId = alarm.alarmId
        if (isRinging(alarmId) || ringResume.isResumePending(alarmId = alarmId)) return true

        alarmsRepository.setAlarmRunning(alarmId = alarmId, running = false)

        // A ring that began between the check and the write marks itself running before or
        // after it; put the flag back if it's this alarm's, so its screen doesn't take it as
        // stopped:
        if (isRinging(alarmId)) {
            alarmsRepository.setAlarmRunning(alarmId = alarmId, running = true)
            return true
        }

        AlarmEventLog.log(context, "RUNNING_FLAG_CLEARED", "id=$alarmId by=$by")
        return false
    }

    private fun isRinging(alarmId: Long): Boolean = ringingGuard.ringingAlarm.value?.alarmId == alarmId
}
