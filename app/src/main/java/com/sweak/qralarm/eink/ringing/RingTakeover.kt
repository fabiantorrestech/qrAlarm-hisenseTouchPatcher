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
 * - its "ring in progress" marker is replaced by the new ring's, so RingResume can't ring it again
 *   later (the owed re-ring does that, as a snooze-style ring);
 * - a notice says it was interrupted and will ring again.
 * A ring whose alarm was already being dismissed (code scanned just before) is not owed.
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
    /**
     * AlarmService, on the main thread right after [newAlarmId]'s ring began and before its
     * marker is written (no suspension point in between): [replacedAlarmId]'s marker still holds
     * its ring's start, and the owed entry is on disk before that marker is replaced, so a kill,
     * throw or cancel later in the delivery can't lose the old ring. B's ring can't end before
     * this returns (its stop also runs on the main thread), so its end always sees the entry.
     */
    fun onRingBegan(replacedAlarmId: Long?, newAlarmId: Long) {
        // Any ring of an owed alarm pays what it was owed:
        owedRingRearm.onRingStarted(alarmId = newAlarmId)
        if (replacedAlarmId == null || replacedAlarmId == newAlarmId) return

        AlarmEventLog.log(context, "RING_TAKEN_OVER", "id=$replacedAlarmId by=$newAlarmId")
        val ringStartedAt = RingInProgressMarker.read(context)
            ?.takeIf { it.alarmId == replacedAlarmId }
            ?.startedAtMillis ?: 0L
        val result = owedRingRearm.recordOwed(
            replacedAlarmId = replacedAlarmId,
            byAlarmId = newAlarmId,
            ringStartedAtMillis = ringStartedAt
        )
        // After the entry, so the notice tells what really happens. Arming it (which cancels the
        // notice) can't come first: nothing arms while a ring is on, and B's end is on this thread.
        when (result) {
            OwedRingRearm.RecordResult.RECORDED ->
                missedAlarmNotifier.reportTakenOver(alarmId = replacedAlarmId, willRingAgain = true)
            OwedRingRearm.RecordResult.WRITE_FAILED ->
                missedAlarmNotifier.reportTakenOver(alarmId = replacedAlarmId, willRingAgain = false)
            // Its code was scanned (or it was stopped) just before: nothing was missed.
            OwedRingRearm.RecordResult.ALREADY_DISMISSED -> Unit
        }
    }

    /**
     * Call after [newAlarmId]'s ring began (and wrote its own marker), after [onRingBegan].
     * Idempotent, and records nothing itself.
     */
    suspend fun onRingReplaced(replacedAlarmId: Long?, newAlarmId: Long) {
        if (replacedAlarmId == null || replacedAlarmId == newAlarmId) return

        // Normally a no-op (the new ring's marker replaced it), kept as a safety net:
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
            AlarmEventLog.log(context, "RING_TAKEN_OVER_FLAG_FAILED", exception.toString())
        }
    }

    /**
     * AlarmService, when a ring ends by any path (null: nothing was ringing): owed alarms are
     * armed to ring again.
     */
    fun onRingEnded(endedAlarmId: Long?) = owedRingRearm.onRingEnded(endedAlarmId)
}
