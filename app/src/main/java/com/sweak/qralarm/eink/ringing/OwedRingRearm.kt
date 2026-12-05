package com.sweak.qralarm.eink.ringing

import android.content.Context
import com.sweak.qralarm.alarm.service.AlarmServiceRingingState
import com.sweak.qralarm.core.domain.alarm.Alarm
import com.sweak.qralarm.core.domain.alarm.AlarmDismissListener
import com.sweak.qralarm.core.domain.alarm.AlarmNotifier
import com.sweak.qralarm.core.domain.alarm.AlarmScheduler
import com.sweak.qralarm.core.domain.alarm.AlarmsRepository
import com.sweak.qralarm.core.domain.alarm.DismissAlarm
import com.sweak.qralarm.core.domain.alarm.getHourAndMinuteOfAlarmTimeInMillis
import com.sweak.qralarm.eink.diag.AlarmEventLog
import com.sweak.qralarm.eink.diag.DiagStorage
import com.sweak.qralarm.eink.diag.SilentTestMode
import com.sweak.qralarm.eink.guard.AlarmScheduleLock
import com.sweak.qralarm.eink.missed.MissedAlarmNotifier
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * E-ink fork: rings a taken-over alarm again once the ring that took it over has ended (user
 * decision, 2026-12-05), so its code, beacon or chain requirement can't be bypassed by another
 * alarm going off.
 *
 * [RingTakeover] writes an [OwedRingStore] entry when a delivery takes over a ring (not if that
 * ring's alarm was already being dismissed). Once nothing
 * rings any more, each owed alarm is scheduled exactly like an alarms-chain re-ring: a snooze
 * (without using one up) about a minute from now, several owed alarms a minute apart. It then
 * rings through AlarmService like any snooze, with its own stop requirements, its snooze count
 * and chain progress as they were, and the silence of its silent-test ring inherited.
 *
 * Triggers:
 * - [onRingEnded]: AlarmService, when a ring ends by any path (stop, snooze, emergency task,
 *   remote or hands-free stop, chain end: all of them end in AlarmService.stopRinging, or
 *   onDestroy if the service is torn down while ringing).
 * - [requestArm] after a takeover, in case the new ring already ended before the entry was written.
 * - [armOwedIfIdle] from AlarmReconciler (process start, 15-min health check), for a process that
 *   died after a ring ended but before the owed alarms were armed, or a ring whose resume was dropped.
 *
 * Bounded: an entry is only written by a real takeover (a new delivery replacing a ring), never
 * for the alarm itself, and an owed alarm's entry is dropped as soon as that alarm rings again by
 * any delivery ([onRingStarted]). So an alarm is never owed while it rings, two alarms can't owe
 * each other, and every new entry needs a new delivery: re-rings stop when the user stops them.
 */
@Singleton
class OwedRingRearm @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val alarmsRepository: AlarmsRepository,
    private val alarmScheduler: AlarmScheduler,
    private val alarmNotifier: AlarmNotifier,
    private val alarmScheduleLock: AlarmScheduleLock,
    private val alarmServiceRingingState: AlarmServiceRingingState,
    private val silentTestMode: SilentTestMode,
    private val missedAlarmNotifier: MissedAlarmNotifier,
    private val clock: Clock
) {
    // Outlives AlarmService, whose scope is cancelled when it stops right after a ring ends:
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // Alarms dismissed (code scanned, stopped, emergency task) since their ring began: a takeover
    // that lands before that ring's stop reaches AlarmService must not owe them a re-ring. In
    // memory only: a ring and its takeover happen in one process.
    private val dismissedDuringRing = mutableSetOf<Long>()

    enum class RecordResult { RECORDED, WRITE_FAILED, ALREADY_DISMISSED }

    /**
     * [RingTakeover], synchronously right after the new ring began and before its marker replaces
     * the old ring's: [replacedAlarmId]'s ring, which started at [ringStartedAtMillis] (0 if
     * unknown), was taken over by [byAlarmId]'s.
     */
    fun recordOwed(replacedAlarmId: Long, byAlarmId: Long, ringStartedAtMillis: Long): RecordResult {
        if (synchronized(dismissedDuringRing) { replacedAlarmId in dismissedDuringRing }) {
            AlarmEventLog.log(context, "RING_OWED_SKIPPED", "id=$replacedAlarmId by=$byAlarmId reason=dismissed")
            return RecordResult.ALREADY_DISMISSED
        }
        val isSilent = silentTestMode.isRingSilenceRemembered(alarmId = replacedAlarmId)
        val isWritten = OwedRingStore.put(
            context,
            OwedRingStore.Entry(
                alarmId = replacedAlarmId,
                byAlarmId = byAlarmId,
                owedSinceMillis = clock.millis(),
                isSilent = isSilent,
                ringStartedAtMillis = ringStartedAtMillis
            )
        )
        AlarmEventLog.log(context, if (isWritten) "RING_OWED" else "RING_OWED_WRITE_FAILED") {
            "id=$replacedAlarmId by=$byAlarmId silent=${if (isSilent) "yes" else "no"} " +
                    "ringStarted=${DiagStorage.isoLocal(ringStartedAtMillis)}"
        }
        return if (isWritten) RecordResult.RECORDED else RecordResult.WRITE_FAILED
    }

    /** A ring of [alarmId] began: whatever it was owed is paid by this ring. */
    fun onRingStarted(alarmId: Long) {
        synchronized(dismissedDuringRing) { dismissedDuringRing -= alarmId }
        val entry = OwedRingStore.remove(context, alarmId) ?: return
        logDropped(entry, reason = "rang")
        missedAlarmNotifier.cancelTakenOverNotice(alarmId = alarmId)
    }

    /**
     * [OwedRingDismissListener]: [alarmId] is being dismissed, so its requirement was met: an
     * owed re-ring is dropped, and a takeover of its current ring won't owe one.
     */
    fun onAlarmDismissing(alarmId: Long, reason: DismissAlarm.Reason) {
        if (reason != DismissAlarm.Reason.CodeScannedBeforeAlarmFired) {
            synchronized(dismissedDuringRing) { dismissedDuringRing += alarmId }
        }
        val entry = OwedRingStore.remove(context, alarmId) ?: return
        logDropped(entry, reason = "dismissed_${reason.name}")
        missedAlarmNotifier.cancelTakenOverNotice(alarmId = alarmId)
    }

    /** SyncCoordinator: the owed entries, to match the other device's stops against. */
    fun owedEntries(): List<OwedRingStore.Entry> = OwedRingStore.readAll(context)

    /**
     * SyncCoordinator: the other device dismissed the very ring [entry] was owed for (its code
     * scanned there), so it is not rung again here.
     */
    fun dropRemoteDismissed(entry: OwedRingStore.Entry) {
        if (!OwedRingStore.removeIfUnchanged(context, entry)) return
        logDropped(entry, reason = "remote_dismissed")
        missedAlarmNotifier.cancelTakenOverNotice(alarmId = entry.alarmId)
    }

    /** AlarmService: [endedAlarmId]'s ring ended (null: nothing was ringing). */
    fun onRingEnded(endedAlarmId: Long?) {
        if (endedAlarmId == null) return
        requestArm(trigger = "ring_end_$endedAlarmId")
    }

    /** Arms the owed alarms off the caller's scope, which may be cancelled any moment. */
    fun requestArm(trigger: String) {
        scope.launch {
            try {
                armOwedIfIdle(trigger)
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                // The entries stay; the next reconcile (at most 15 min) tries again.
                AlarmEventLog.log(context, "RING_OWED_ARM_FAILED") {
                    "trigger=$trigger error=${exception.javaClass.simpleName}"
                }
            }
        }
    }

    /**
     * Arms every owed alarm, unless something rings (its end arms them) or a ring cut off by
     * process death may still be resumed ([RingInProgressMarker] on disk: RingResume decides
     * first). Runs to the end once begun, so an alarm is never left snoozed without being armed.
     */
    suspend fun armOwedIfIdle(trigger: String) = withContext(NonCancellable) {
        if (OwedRingStore.readAll(context).isEmpty()) return@withContext
        alarmScheduleLock.withLock {
            if (alarmServiceRingingState.isAnyAlarmRinging) return@withLock
            if (RingInProgressMarker.read(context) != null) return@withLock

            var armedCount = 0
            // Oldest first, a minute apart, so they don't take over from each other at once:
            OwedRingStore.readAll(context).forEach { entry ->
                val ringAtMillis = clock.millis() + FIRST_DELAY_MILLIS + armedCount * STAGGER_MILLIS
                try {
                    if (armOne(entry, ringAtMillis, trigger)) armedCount++
                } catch (exception: Exception) {
                    // e.g. SecurityException when exact alarms aren't allowed. The entry stays,
                    // so the next reconcile (at most 15 min) tries again; the others go on.
                    AlarmEventLog.log(context, "RING_OWED_ARM_FAILED") {
                        "id=${entry.alarmId} trigger=$trigger error=${exception.javaClass.simpleName}"
                    }
                }
            }
        }
    }

    /** Under [AlarmScheduleLock]. True if [entry]'s alarm was armed for [ringAtMillis]. */
    private suspend fun armOne(entry: OwedRingStore.Entry, ringAtMillis: Long, trigger: String): Boolean {
        val alarm = alarmsRepository.getAlarm(alarmId = entry.alarmId)
        val dropReason = dropReason(entry, alarm)
        if (alarm == null || dropReason != null) {
            // Paid or replaced meanwhile: nothing to drop.
            if (!OwedRingStore.removeIfUnchanged(context, entry)) return false
            logDropped(entry, reason = dropReason ?: "alarm_gone")
            if (dropReason == REASON_TOO_OLD) {
                missedAlarmNotifier.reportTakenOverNotRungAgain(alarmId = entry.alarmId)
            } else {
                missedAlarmNotifier.cancelTakenOverNotice(alarmId = entry.alarmId)
            }
            return false
        }

        // Checked again right before arming: the alarm's own delivery may have rung (and paid the
        // entry) while this loop ran, or the user dismissed it.
        if (OwedRingStore.read(context, entry.alarmId) != entry) {
            AlarmEventLog.log(context, "RING_OWED_ARM_SKIPPED", "id=${entry.alarmId} reason=entry_changed")
            return false
        }

        // Scheduled like an alarms-chain re-ring (eink/chain/AlarmChain.kt):
        alarmsRepository.addOrEditAlarm(
            alarm = alarm.copy(
                snoozeConfig = alarm.snoozeConfig.copy(
                    isAlarmSnoozed = true,
                    nextSnoozedAlarmTimeInMillis = ringAtMillis
                )
            )
        )
        alarmScheduler.setAlarm(
            alarmId = entry.alarmId,
            alarmTimeInMillis = ringAtMillis,
            isSnoozeAlarm = true
        )
        // A silent ring's continuation inherits its silence; refreshed, so its age bound
        // counts from now rather than from when the taken-over ring began:
        if (entry.isSilent) silentTestMode.rememberRingSilence(alarmId = entry.alarmId, isSilent = true)
        // Only once armed: a process death before this leaves the entry for the reconciler. A
        // newer entry (a takeover of the alarm in the meantime) stays.
        OwedRingStore.removeIfUnchanged(context, entry)

        AlarmEventLog.log(context, "RING_OWED_ARMED") {
            "id=${entry.alarmId} at=${DiagStorage.isoLocal(ringAtMillis)} by=${entry.byAlarmId} " +
                    "silent=${if (entry.isSilent) "yes" else "no"} trigger=$trigger"
        }

        // The upcoming-alarm notification replaces the "taken over" notice:
        missedAlarmNotifier.cancelTakenOverNotice(alarmId = entry.alarmId)
        try {
            val (hourOfDay, minute) = getHourAndMinuteOfAlarmTimeInMillis(ringAtMillis, clock.zone)
            alarmNotifier.showUpcomingAlarmNotification(
                alarmId = entry.alarmId,
                alarmHourOfDay = hourOfDay,
                alarmMinute = minute,
                isSnoozeAlarm = true
            )
        } catch (_: Exception) { /* only a notice: the re-ring is armed */
        }
        return true
    }

    private fun dropReason(entry: OwedRingStore.Entry, alarm: Alarm?): String? {
        if (alarm == null) return "alarm_gone"
        // Left behind (e.g. the device was off for a long time): don't ring a stale alarm.
        if (abs(clock.millis() - entry.owedSinceMillis) > MAX_OWED_AGE_MILLIS) return REASON_TOO_OLD
        // A ringing Once alarm is already disabled by its ring start (StartAlarmRinging ->
        // AdvanceAlarmToNextOccurrence -> DisableAlarm), so only a repeating one shows a disable
        // by the user (as in RingResume):
        if (alarm.repeatingMode is Alarm.RepeatingMode.Days && !alarm.isAlarmEnabled) return "disabled"
        // A snooze or chain re-ring is already on its way: that ring has the alarm's requirements.
        val snoozeTime = alarm.snoozeConfig.nextSnoozedAlarmTimeInMillis
        if (alarm.snoozeConfig.isAlarmSnoozed && snoozeTime != null && snoozeTime > clock.millis()) {
            return "already_pending"
        }
        return null
    }

    private fun logDropped(entry: OwedRingStore.Entry, reason: String) {
        AlarmEventLog.log(context, "RING_OWED_DROPPED") {
            "id=${entry.alarmId} reason=$reason by=${entry.byAlarmId} " +
                    "since=${DiagStorage.isoLocal(entry.owedSinceMillis)}"
        }
    }

    companion object {
        private const val FIRST_DELAY_MILLIS = 60_000L
        private const val STAGGER_MILLIS = 60_000L

        // A whole night: an alarm can be taken over by one that rings, unstopped, for hours.
        private const val MAX_OWED_AGE_MILLIS = 12 * 60 * 60_000L
        private const val REASON_TOO_OLD = "too_old"
    }
}

/**
 * A dismissal of an alarm (its code scanned, or its emergency task done, just as another alarm
 * took over) means its requirement was met: it is not rung again ([OwedRingRearm.onAlarmDismissing]).
 */
class OwedRingDismissListener @Inject constructor(
    private val owedRingRearm: OwedRingRearm
) : AlarmDismissListener {
    override suspend fun onAlarmDismissing(alarmId: Long, reason: DismissAlarm.Reason) {
        owedRingRearm.onAlarmDismissing(alarmId, reason)
    }

    override suspend fun onAlarmDismissed(alarmId: Long, reason: DismissAlarm.Reason) {}
}

@Module
@InstallIn(SingletonComponent::class)
abstract class OwedRingModule {
    @Binds
    @IntoSet
    abstract fun bindOwedRingDismissListener(listener: OwedRingDismissListener): AlarmDismissListener
}
