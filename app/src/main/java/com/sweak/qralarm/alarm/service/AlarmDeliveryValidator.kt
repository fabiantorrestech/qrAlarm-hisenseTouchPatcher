package com.sweak.qralarm.alarm.service

import com.sweak.qralarm.core.domain.alarm.Alarm
import com.sweak.qralarm.eink.guard.DeliveryTiming
import java.time.Clock
import javax.inject.Inject

class AlarmDeliveryValidator @Inject constructor(
    private val clock: Clock
) {
    fun validate(alarm: Alarm?, isSnoozeAlarm: Boolean?): Verdict {
        if (alarm == null) return Verdict.StopEarly

        // E-ink fork: shared with the reconciler, missed notice and early re-arm.
        val scheduledTimeInMillis = DeliveryTiming.scheduledTimeInMillis(alarm, isSnoozeAlarm)
            ?: return Verdict.Ring(waitMillis = 0)
        val launchDelayInMillis = clock.millis() - scheduledTimeInMillis

        if (launchDelayInMillis !in -EARLY_LAUNCH_TOLERANCE_MS..ABNORMAL_LAUNCH_TOLERANCE_MS) {
            return Verdict.StopEarly
        }

        return Verdict.Ring(waitMillis = (-launchDelayInMillis).coerceAtLeast(0))
    }

    sealed interface Verdict {
        data class Ring(val waitMillis: Long) : Verdict
        data object StopEarly : Verdict
    }

    private companion object {
        const val ABNORMAL_LAUNCH_TOLERANCE_MS = DeliveryTiming.LATE_TOLERANCE_MS // E-ink fork
        const val EARLY_LAUNCH_TOLERANCE_MS = DeliveryTiming.EARLY_TOLERANCE_MS // E-ink fork
    }
}
