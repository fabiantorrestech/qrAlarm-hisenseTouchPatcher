package com.sweak.qralarm.alarm.service

import com.sweak.qralarm.eink.disarm.HandsFreeDisarmRunner
import com.sweak.qralarm.sync.SyncCoordinator
import com.sweak.qralarm.eink.ringing.EInkRingingGuard
import com.sweak.qralarm.eink.ringing.EInkRingStart
import com.sweak.qralarm.eink.ringing.RingResume
import com.sweak.qralarm.eink.ringing.RingTakeover
import com.sweak.qralarm.eink.diag.AlarmEventLog
import com.sweak.qralarm.eink.diag.DiagText
import com.sweak.qralarm.eink.missed.MissedAlarmNotifier
import com.sweak.qralarm.eink.guard.EarlyDeliveryRearm
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.ServiceCompat
import com.sweak.qralarm.alarm.QRAlarmManager
import com.sweak.qralarm.alarm.service.session.RingingSession
import com.sweak.qralarm.core.domain.alarm.AlarmsRepository
import com.sweak.qralarm.core.domain.alarm.HandleEarlyStoppedAlarm
import com.sweak.qralarm.core.domain.alarm.StartAlarmRinging
import com.sweak.qralarm.core.domain.user.UserDataRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds

@AndroidEntryPoint
class AlarmService : Service() {

    // Everything in the service runs on the main thread, so its state needs no synchronisation
    // and a block without suspension points is atomic:
    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    @Inject
    lateinit var alarmsRepository: AlarmsRepository
    @Inject
    lateinit var qrAlarmManager: QRAlarmManager
    @Inject
    lateinit var handleEarlyStoppedAlarm: HandleEarlyStoppedAlarm
    @Inject
    lateinit var startAlarmRinging: StartAlarmRinging
    @Inject
    lateinit var userDataRepository: UserDataRepository
    @Inject
    lateinit var alarmDeliveryValidator: AlarmDeliveryValidator
    @Inject
    lateinit var alarmNotificationFactory: AlarmNotificationFactory
    @Inject
    lateinit var ringingSessionFactory: RingingSession.Factory
    @Inject
    lateinit var alarmServiceRingingState: AlarmServiceRingingState
    @Inject
    lateinit var eInkRingingGuard: EInkRingingGuard
    @Inject
    lateinit var handsFreeDisarmRunner: HandsFreeDisarmRunner
    @Inject
    lateinit var syncCoordinator: SyncCoordinator
    // E-ink fork: reports deliveries that came too late to ring:
    @Inject
    lateinit var missedAlarmNotifier: MissedAlarmNotifier
    // E-ink fork: chain reset, ring resume and its crash-safe marker around a ring start:
    @Inject
    lateinit var eInkRingStart: EInkRingStart
    // E-ink fork: an early delivery re-arms its alarm instead of advancing it:
    @Inject
    lateinit var earlyDeliveryRearm: EarlyDeliveryRearm
    // E-ink fork: finishes off a ring that another alarm took over, and rings it again later:
    @Inject
    lateinit var ringTakeover: RingTakeover

    private var ringingSession: RingingSession? = null
    private var foregroundAlarmId: Long? = null
    private var pendingDeliveryCount = 0
    private var lastStartId = 0

    override fun onStartCommand(intent: Intent, flags: Int, startId: Int): Int {
        lastStartId = startId

        if (intent.action == ACTION_STOP_RINGING) {
            // E-ink fork: a stop for another alarm than the one ringing (it was taken over) is ignored:
            if (isStopForAnotherAlarm(intent)) return START_NOT_STICKY
            stopRinging()
            return START_NOT_STICKY
        }

        val alarmId = intent.extras?.getLong(EXTRA_ALARM_ID)
        var shouldStopService = alarmId == null

        // A delivery must not replace the notification of an alarm that is already ringing until
        // it is known to ring itself, so the foreground requirement is met with the ringing one's:
        val foregroundNotificationAlarmId = ringingSession?.alarm?.alarmId ?: alarmId ?: 0

        if (!enterForeground(alarmId = foregroundNotificationAlarmId)) shouldStopService = true

        pendingDeliveryCount++

        val isSnoozeAlarm = intent.extras?.getBoolean(EXTRA_IS_SNOOZE_ALARM)
        // E-ink fork: a ring cut off by process death, started again by RingResume:
        val isResume = RingResume.isResumeIntent(intent)

        serviceScope.launch {
            handleDelivery(
                alarmId = alarmId ?: 0,
                isSnoozeAlarm = isSnoozeAlarm,
                shouldStopService = shouldStopService,
                isResume = isResume
            )
        }

        return START_NOT_STICKY
    }

    private suspend fun handleDelivery(
        alarmId: Long,
        isSnoozeAlarm: Boolean?,
        shouldStopService: Boolean,
        isResume: Boolean = false
    ) {
        if (shouldStopService) {
            stopDeliveryEarly(alarmId = alarmId, isAlarmMissed = true)
            return
        }

        val alarm = alarmsRepository.getAlarm(alarmId = alarmId)
        // E-ink fork: a resumed ring skips the on-time check, its time has moved on (eink/ringing/RingResume.kt):
        val verdict = if (isResume) AlarmDeliveryValidator.Verdict.Ring(waitMillis = 0)
        else alarmDeliveryValidator.validate(alarm = alarm, isSnoozeAlarm = isSnoozeAlarm)
        // E-ink fork: diagnostics event log:
        AlarmEventLog.log(this, "DELIVERY") { DiagText.delivery(alarmId, alarm, isSnoozeAlarm, verdict) }

        if (alarm == null || verdict !is AlarmDeliveryValidator.Verdict.Ring) {
            // E-ink fork: an early delivery is re-armed for its real time, not advanced (eink/guard/EarlyDeliveryRearm.kt):
            if (alarm != null && earlyDeliveryRearm.rearmIfEarly(alarm, isSnoozeAlarm)) {
                pendingDeliveryCount--
                stopSelfIfIdle()
                return
            }
            // E-ink fork: a delivery that came too late is reported, not dropped silently:
            if (alarm != null) missedAlarmNotifier.reportIfLate(alarm, isSnoozeAlarm)
            stopDeliveryEarly(alarmId = alarmId, isAlarmMissed = false)
            return
        }

        // An early delivery is waited out, so that the alarm rings on time and the rescheduling
        // that happens on alarm launch does not schedule the very same occurrence again:
        if (verdict.waitMillis > 0) delay(verdict.waitMillis.milliseconds)

        // E-ink fork: chain reset, or a resumed ring's last check (eink/ringing/EInkRingStart.kt):
        if (!eInkRingStart.beforeRing(alarm, isSnoozeAlarm, isResume, isAnotherRingActive = ringingSession != null)) {
            pendingDeliveryCount--
            stopSelfIfIdle()
            return
        }

        val replacedAlarmId = ringingSession?.alarm?.alarmId // E-ink fork: see RingTakeover.
        beginRingingSession(
            session = ringingSessionFactory.create(alarm = alarm),
            // E-ink fork: sync matches a resumed ring by its original start:
            resumedRingStartedAt = eInkRingStart.resumedRingStartedAt(alarmId, isResume)
        )
        // E-ink fork: the ring this one took over is owed a re-ring, before its marker is replaced:
        ringTakeover.onRingBegan(replacedAlarmId = replacedAlarmId, newAlarmId = alarmId)
        // E-ink fork: crash-safe "ring in progress" marker, on disk before anything else:
        eInkRingStart.afterRingBegan(alarmId, isSnoozeAlarm, ringingSession?.isSilentTest == true, isResume)

        startAlarmRinging(alarmId = alarmId, isSnoozeAlarm = isSnoozeAlarm)
        // E-ink fork: the ring this one took over: running flag cleared:
        ringTakeover.onRingReplaced(replacedAlarmId = replacedAlarmId, newAlarmId = alarmId)
    }

    private suspend fun stopDeliveryEarly(alarmId: Long, isAlarmMissed: Boolean) {
        // E-ink fork: diagnostics event log:
        AlarmEventLog.log(this, "STOP_EARLY", "id=$alarmId isAlarmMissed=$isAlarmMissed")
        qrAlarmManager.cancelUpcomingAlarmNotification(alarmId = alarmId)

        if (isAlarmMissed) {
            userDataRepository.setAlarmMissedDetected(detected = true)
        } else {
            handleEarlyStoppedAlarm(alarmId = alarmId)
        }

        pendingDeliveryCount--
        stopSelfIfIdle()
    }

    // The service is a singleton, so an alarm delivered while another one rings takes over from it.
    // The ringing state is set before StartAlarmRinging marks the alarm as running, otherwise
    // MainViewModel would see a running alarm that isn't ringing and reset it:
    private fun beginRingingSession(session: RingingSession, resumedRingStartedAt: Long? = null) {
        pendingDeliveryCount--

        handsFreeDisarmRunner.stop()
        syncCoordinator.onRingStopped()
        eInkRingingGuard.stop()
        ringingSession?.stop()

        val alarmId = session.alarm.alarmId

        if (foregroundAlarmId != alarmId) enterForeground(alarmId = alarmId)

        ringingSession = session
        alarmServiceRingingState.onRingingStarted()

        session.start()
        // E-ink fork: diagnostics event log:
        AlarmEventLog.log(this, "RING_START", "id=$alarmId silent=${if (session.isSilentTest) "yes" else "no"}")
        // E-ink fork: block volume down / keep ringer on (skipped in silent test mode), and
        // publish the ringing alarm:
        eInkRingingGuard.start(session.alarm, isSilentTest = session.isSilentTest)
        // E-ink fork: beacon / earbuds listen here, independent of which screen is open:
        handsFreeDisarmRunner.start(session.alarm)
        // Phone <-> Touch sync: listen for this ring being stopped on the other device:
        syncCoordinator.onRingStarted(session.alarm, session.isSilentTest, resumedRingStartedAt)
    }

    // E-ink fork: a stop names its alarm; one for an alarm that no longer rings must not end the
    // ring of the alarm that took over from it:
    private fun isStopForAnotherAlarm(intent: Intent): Boolean {
        if (!intent.hasExtra(EXTRA_ALARM_ID)) return false
        val stopForAlarmId = intent.getLongExtra(EXTRA_ALARM_ID, 0L)
        val ringingAlarmId = ringingSession?.alarm?.alarmId ?: return false
        if (stopForAlarmId == ringingAlarmId) return false

        AlarmEventLog.log(this, "RING_STOP_IGNORED", "stopFor=$stopForAlarmId ringing=$ringingAlarmId")
        return true
    }

    private fun stopRinging() {
        val endedAlarmId = ringingSession?.alarm?.alarmId // E-ink fork: see onRingEnded below.
        // E-ink fork: diagnostics event log:
        AlarmEventLog.log(this, "RING_STOP", "id=${ringingSession?.alarm?.alarmId ?: "none"} by=stopRinging")
        handsFreeDisarmRunner.stop()
        syncCoordinator.onRingStopped()
        eInkRingingGuard.stop()
        ringingSession?.stop()
        ringingSession = null
        alarmServiceRingingState.onRingingStopped()
        // E-ink fork: alarms this ring took over ring again (eink/ringing/OwedRingRearm.kt):
        ringTakeover.onRingEnded(endedAlarmId)

        stopSelfIfIdle()
    }

    // A delivery still being handled, for example one waiting out an early delivery, keeps the
    // service alive after the ringing alarm is dismissed:
    private fun stopSelfIfIdle() {
        if (ringingSession != null || pendingDeliveryCount > 0) return

        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        foregroundAlarmId = null

        stopSelfResult(lastStartId)
    }

    private fun enterForeground(alarmId: Long): Boolean {
        try {
            ServiceCompat.startForeground(
                this,
                alarmId.toInt(),
                alarmNotificationFactory.create(alarmId = alarmId),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                } else 0
            )
            foregroundAlarmId = alarmId
            return true
        } catch (exception: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                exception is ForegroundServiceStartNotAllowedException
            ) {
                return false
            }

            throw exception
        }
    }

    override fun onDestroy() {
        val endedAlarmId = ringingSession?.alarm?.alarmId // E-ink fork: see onRingEnded below.
        // E-ink fork: diagnostics event log:
        AlarmEventLog.log(this, "RING_STOP", "id=${ringingSession?.alarm?.alarmId ?: "none"} by=onDestroy")
        handsFreeDisarmRunner.stop()
        syncCoordinator.onRingStopped()
        eInkRingingGuard.stop()
        ringingSession?.stop()
        ringingSession = null
        alarmServiceRingingState.onRingingStopped()
        // E-ink fork: alarms this ring took over ring again (eink/ringing/OwedRingRearm.kt):
        ringTakeover.onRingEnded(endedAlarmId)

        serviceScope.cancel()

        super.onDestroy()
    }

    override fun onBind(intent: Intent?) = null

    companion object {
        const val EXTRA_ALARM_ID = "alarmId"
        const val EXTRA_IS_SNOOZE_ALARM = "isSnoozeAlarm"
        private const val ACTION_STOP_RINGING = "com.sweak.qralarm.STOP_RINGING"

        fun stopRinging(context: Context, alarmId: Long) {
            try {
                context.startService(
                    Intent(context, AlarmService::class.java)
                        .setAction(ACTION_STOP_RINGING)
                        .putExtra(EXTRA_ALARM_ID, alarmId) // E-ink fork: see isStopForAnotherAlarm.
                )
            } catch (_: IllegalStateException) {
                context.stopService(Intent(context, AlarmService::class.java))
            }
        }
    }
}
