package com.sweak.qralarm.eink.ringing

import com.sweak.qralarm.core.domain.alarm.Alarm
import com.sweak.qralarm.eink.chain.AlarmChain
import javax.inject.Inject

/**
 * E-ink fork: AlarmService's two hooks around the start of a ring, so the upstream service only
 * calls in here.
 *
 * - [beforeRing]: right before beginRingingSession. A delivered fresh occurrence resets stale
 *   chain progress first ([AlarmChain.onFreshRingStarting]), before any stop of this ring could
 *   have written progress. A resumed ring ([RingResume]) gets its last check instead, which never
 *   suspends, so nothing can change between that check and the ring beginning.
 * - [afterRingBegan]: right after beginRingingSession, before StartAlarmRinging: the crash-safe
 *   "ring in progress" marker.
 */
class EInkRingStart @Inject constructor(
    private val ringResume: RingResume,
    private val alarmChain: AlarmChain
) {
    /** False if the delivery must not ring (only ever for a resumed ring). */
    suspend fun beforeRing(
        alarm: Alarm,
        isSnoozeAlarm: Boolean?,
        isResume: Boolean,
        isAnotherRingActive: Boolean
    ): Boolean {
        if (isResume) return ringResume.shouldResumeNow(alarm, isAnotherRingActive)
        alarmChain.onFreshRingStarting(alarmId = alarm.alarmId, isSnoozeAlarm = isSnoozeAlarm)
        return true
    }

    /** When a resumed ring first started (before the process died), for sync; null otherwise. */
    fun resumedRingStartedAt(alarmId: Long, isResume: Boolean): Long? =
        if (isResume) ringResume.originalRingStartedAt(alarmId) else null

    fun afterRingBegan(alarmId: Long, isSnoozeAlarm: Boolean?, isSilent: Boolean, isResume: Boolean) {
        ringResume.onRingStarted(alarmId, isSnoozeAlarm, isSilent, isResume)
    }
}
