package com.sweak.qralarm.eink.chain

import android.content.Context
import com.sweak.qralarm.core.domain.alarm.AlarmDismissListener
import com.sweak.qralarm.core.domain.alarm.AlarmNotifier
import com.sweak.qralarm.core.domain.alarm.AlarmScheduler
import com.sweak.qralarm.core.domain.alarm.AlarmsRepository
import com.sweak.qralarm.core.domain.alarm.DismissAlarm
import com.sweak.qralarm.eink.diag.AlarmEventLog
import com.sweak.qralarm.eink.diag.SilentTestMode
import com.sweak.qralarm.eink.guard.AlarmScheduleLock
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import com.sweak.qralarm.eink.settings.EInkSettingsRepository
import java.time.Clock
import java.time.Instant
import javax.inject.Inject

/**
 * E-ink fork: "Alarms chain". After a chained alarm is stopped, it rings again after each of its
 * follow-up delays, so going back to bed doesn't work. A follow-up ring is scheduled exactly like
 * a snooze (without using one up), so boot rescheduling, the guard and the home screen already
 * know how to handle it.
 */
class AlarmChain @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val alarmsRepository: AlarmsRepository,
    private val alarmScheduler: AlarmScheduler,
    private val alarmNotifier: AlarmNotifier,
    private val settings: EInkSettingsRepository,
    private val clock: Clock,
    private val alarmScheduleLock: AlarmScheduleLock,
    private val silentTestMode: SilentTestMode
) : AlarmDismissListener {

    /**
     * Called by AlarmService (via EInkRingStart) right before a delivered ring begins, so no stop
     * of this ring can have written progress yet. A fresh occurrence (not a snooze or chain
     * re-ring, which are both isSnooze=true) starts its own chain: progress left behind by an
     * earlier occurrence whose chain never finished (e.g. a re-ring killed mid-ring, so its stop
     * never ran) would otherwise end this one's chain at once. Not called for a resumed ring: its
     * first part already did this. Serialized with the chain's own read-write-arm step.
     */
    suspend fun onFreshRingStarting(alarmId: Long, isSnoozeAlarm: Boolean?) {
        if (isSnoozeAlarm != false) return
        try {
            alarmScheduleLock.withLock {
                val stale = settings.getChainProgress(alarmId) ?: return@withLock
                settings.setChainProgress(alarmId, null)
                AlarmEventLog.log(context, "CHAIN_RESET", "id=$alarmId nextIndex=${stale.nextIndex}")
            }
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: Exception) { /* settings unreadable: never break a ring for this */
        }
    }

    override suspend fun onAlarmDismissed(alarmId: Long, reason: DismissAlarm.Reason) {
        val continuesChain = reason == DismissAlarm.Reason.CodeScanned ||
                reason == DismissAlarm.Reason.StoppedWithoutCode
        if (!continuesChain) {
            settings.setChainProgress(alarmId, null)
            silentTestMode.forgetRingSilence(alarmId)
            return
        }

        // Read, write and arm as one step, serialized with AlarmReconciler:
        alarmScheduleLock.withLock { scheduleNextChainRing(alarmId) }
    }

    /**
     * A chain re-ring inherits the silence of the ring it continues (kept by SilentTestMode), so
     * that is forgotten only when no re-ring follows: the dismissal ends the sequence.
     */
    private suspend fun scheduleNextChainRing(alarmId: Long) {
        val alarm = alarmsRepository.getAlarm(alarmId = alarmId)
        if (alarm == null) {
            silentTestMode.forgetRingSilence(alarmId)
            return
        }
        val now = clock.millis()
        val decision = ChainPlanner.onStopped(
            delaysMinutes = if (alarm.isUsingCode) alarm.einkOptions.chainDelaysMinutes else emptyList(),
            progress = settings.getChainProgress(alarmId),
            nowMillis = now
        )

        when (decision) {
            is ChainPlanner.Decision.Finish -> {
                settings.setChainProgress(alarmId, null)
                silentTestMode.forgetRingSilence(alarmId)
            }
            is ChainPlanner.Decision.RingAgain -> {
                alarmsRepository.addOrEditAlarm(
                    alarm = alarm.copy(
                        snoozeConfig = alarm.snoozeConfig.copy(
                            isAlarmSnoozed = true,
                            nextSnoozedAlarmTimeInMillis = decision.ringAtMillis
                        )
                    )
                )
                alarmScheduler.setAlarm(
                    alarmId = alarmId,
                    alarmTimeInMillis = decision.ringAtMillis,
                    isSnoozeAlarm = true
                )
                val ringAt = Instant.ofEpochMilli(decision.ringAtMillis).atZone(clock.zone)
                alarmNotifier.showUpcomingAlarmNotification(
                    alarmId = alarmId,
                    alarmHourOfDay = ringAt.hour,
                    alarmMinute = ringAt.minute,
                    isSnoozeAlarm = true
                )
                settings.setChainProgress(alarmId, decision.progress)
            }
        }
    }
}
