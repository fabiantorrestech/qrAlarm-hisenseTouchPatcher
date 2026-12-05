package com.sweak.qralarm.eink.ringing

import android.content.Context
import com.sweak.qralarm.core.domain.alarm.AlarmsRepository
import com.sweak.qralarm.eink.diag.AlarmEventLog
import com.sweak.qralarm.eink.guard.AlarmScheduleLock
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

/**
 * E-ink fork: AlarmService lets a newly delivered alarm take over from the one ringing; upstream
 * only stops the old ring's sound. The old alarm was already moved on when its ring started
 * (StartAlarmRinging: next occurrence armed, or a Once alarm disabled), so upstream treats it as
 * rung: no snooze and no missed notice. This keeps that, and also finishes what a stop would have
 * done for it:
 * - its running flag is cleared, so MainViewModel can't open its screen while the new one rings,
 *   and AlarmReconciler stops skipping it;
 * - its "ring in progress" marker is cleared, so RingResume can't ring it again later.
 */
class RingTakeover @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val alarmsRepository: AlarmsRepository,
    private val alarmScheduleLock: AlarmScheduleLock
) {
    /** Call after [newAlarmId]'s ring began (and wrote its own marker). */
    suspend fun onRingReplaced(replacedAlarmId: Long?, newAlarmId: Long) {
        if (replacedAlarmId == null || replacedAlarmId == newAlarmId) return

        AlarmEventLog.log(context, "RING_REPLACED", "id=$replacedAlarmId by=$newAlarmId")
        RingInProgressMarker.clearIfFor(context, replacedAlarmId, by = "replaced")

        try {
            // Under the lock: the old ring's StartAlarmRinging may still be in SetAlarm, which
            // writes back the whole alarm it read (running flag included) under this lock.
            alarmScheduleLock.withLock {
                alarmsRepository.setAlarmRunning(alarmId = replacedAlarmId, running = false)
            }
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            // Must not stop the new ring from starting; MainViewModel clears it once nothing rings.
            AlarmEventLog.log(context, "RING_REPLACED_FLAG_FAILED", exception.toString())
        }
    }
}
