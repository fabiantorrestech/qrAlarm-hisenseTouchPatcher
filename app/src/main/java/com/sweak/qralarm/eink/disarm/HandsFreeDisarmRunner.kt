package com.sweak.qralarm.eink.disarm

import com.sweak.qralarm.core.domain.alarm.Alarm
import com.sweak.qralarm.core.domain.alarm.AlarmsRepository
import com.sweak.qralarm.core.domain.alarm.DismissAlarm
import com.sweak.qralarm.core.domain.alarm.StopAlarmRinging
import com.sweak.qralarm.eink.ringing.EInkRingingGuard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * E-ink fork: listens for the beacon / earbuds while an alarm rings. It lives with the ringing
 * service rather than a screen, so it keeps working on the code-entry screen, after Back, or with
 * no alarm screen at all. It stops the alarm itself and then tells any open alarm screen to close.
 */
@Singleton
class HandsFreeDisarmRunner @Inject constructor(
    private val handsFreeDisarm: HandsFreeDisarm,
    private val alarmsRepository: AlarmsRepository,
    private val dismissAlarm: DismissAlarm,
    private val stopAlarmRinging: StopAlarmRinging,
    private val ringingGuard: EInkRingingGuard,
    private val deviceProfile: com.sweak.qralarm.eink.DeviceProfile
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null

    private val _hint = MutableStateFlow<HandsFreeHint?>(null)
    /** What the alarm screens show: which hands-free methods are listening for this alarm. */
    val hint: StateFlow<HandsFreeHint?> = _hint.asStateFlow()

    data class HandsFreeHint(val alarmId: Long, val text: String)

    /** Call when [alarm] starts ringing (after any previous ring was stopped). */
    fun start(alarm: Alarm) {
        stop()
        if (!alarm.isUsingCode) return

        val alarmId = alarm.alarmId
        val options = alarm.einkOptions

        job = scope.launch {
            // Beacon / earbuds are the no-camera methods; with a camera the editor doesn't offer
            // them, so they never stop an alarm there.
            if (deviceProfile.currentHasCamera()) return@launch

            val methods = handsFreeDisarm.availableMethods(options)
            _hint.value = HandsFreeDisarm.hintFor(methods)?.let { HandsFreeHint(alarmId, it) }

            try {
                handsFreeDisarm.awaitDisarm(options)
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                return@launch
            }

            // Finish even though stopping the ring cancels this listener:
            withContext(NonCancellable) {
                val current = alarmsRepository.getAlarm(alarmId = alarmId)
                if (current?.isAlarmRunning != true) return@withContext

                dismissAlarm(alarmId = alarmId, reason = DismissAlarm.Reason.CodeScanned)
                _hint.value = null
                // Clears "do not leave" at once, so closing the alarm screen isn't undone:
                ringingGuard.stopFor(alarmId)
                ringingGuard.signalExternalStop(alarmId)
                stopAlarmRinging(alarmId = alarmId)
            }
        }
    }

    /** Call when ringing stops for any reason. */
    fun stop() {
        job?.cancel()
        job = null
        _hint.value = null
    }
}
