package com.sweak.qralarm.eink.ringing

import android.content.Context
import com.sweak.qralarm.core.domain.alarm.AlarmsRepository
import com.sweak.qralarm.eink.diag.AlarmEventLog
import com.sweak.qralarm.eink.guard.AlarmScheduleLock
import com.sweak.qralarm.eink.missed.MissedAlarmNotifier
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

/**
 * E-ink fork: AlarmService lets a newly delivered alarm take over from the one ringing; upstream
 * only stops the old ring's sound. The old alarm was already moved on when its ring started
 * (StartAlarmRinging: next occurrence armed, or a Once alarm disabled), so upstream treats it as
 * rung. Here it is owed a re-ring instead (user decision, 2026-12-05): once the newer ring ends,
 * [OwedRingRearm] rings it again, so its code or chain requirement can't be bypassed. This also
 * finishes what a stop would have done for the old ring, and tells the user:
 * - its running flag is cleared, so MainViewModel can't open its screen while the new one rings,
 *   and AlarmReconciler stops skipping it;
 * - its "ring in progress" marker is cleared, so RingResume can't ring it again later (the owed
 *   re-ring does that, as a snooze-style ring);
 * - a notice says it was interrupted and will ring again.
 *
 * Ping-pong is bounded: see [OwedRingRearm].
 */
class RingTakeover @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val alarmsRepository: AlarmsRepository,
    private val alarmScheduleLock: AlarmScheduleLock,
    private val missedAlarmNotifier: MissedAlarmNotifier,
    private val owedRingRearm: OwedRingRearm
) {
    /** Call after [newAlarmId]'s ring began (and wrote its own marker). */
    suspend fun onRingReplaced(replacedAlarmId: Long?, newAlarmId: Long) {
        // Any ring of an owed alarm pays what it was owed:
        owedRingRearm.onRingStarted(alarmId = newAlarmId)
        if (replacedAlarmId == null || replacedAlarmId == newAlarmId) return

        AlarmEventLog.log(context, "RING_TAKEN_OVER", "id=$replacedAlarmId by=$newAlarmId")
        RingInProgressMarker.clearIfFor(context, replacedAlarmId, by = "replaced")
        // Before the entry, so arming it (which cancels this notice) can't come first:
        missedAlarmNotifier.reportTakenOver(alarmId = replacedAlarmId)
        // With the marker gone, only this entry brings the old ring back:
        owedRingRearm.recordOwed(replacedAlarmId = replacedAlarmId, byAlarmId = newAlarmId)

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
            AlarmEventLog.log(context, "RING_TAKEN_OVER_FLAG_FAILED", exception.toString())
        }

        // The new ring may already have ended before the entry was written; a no-op otherwise:
        owedRingRearm.requestArm(trigger = "taken_over")
    }

    /**
     * AlarmService, when a ring ends by any path (null: nothing was ringing): owed alarms are
     * armed to ring again.
     */
    fun onRingEnded(endedAlarmId: Long?) = owedRingRearm.onRingEnded(endedAlarmId)
}
