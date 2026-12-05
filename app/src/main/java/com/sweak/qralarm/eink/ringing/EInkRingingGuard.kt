package com.sweak.qralarm.eink.ringing

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.os.Build
import com.sweak.qralarm.core.domain.alarm.Alarm
import com.sweak.qralarm.eink.alarm.EInkAlarmOptions
import com.sweak.qralarm.eink.diag.AlarmEventLog
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.ceil

/**
 * E-ink fork: the alarm-side half of the Pro-style options, active only while an alarm rings.
 *
 * - Block volume down: the alarm stream can't drop below the level it started ringing at.
 * - Keep ringer on: ringer mode is forced to normal, the alarm volume to at least 70%, and Do Not
 *   Disturb "total silence" is relaxed to "alarms only" (needs DND access, Android 14 and older
 *   only, see [relaxDoNotDisturb]). All restored after.
 *
 * It also publishes which alarm is ringing, for the accessibility service and the alarm screen.
 */
@Singleton
class EInkRingingGuard @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val audioManager: AudioManager
) {
    data class RingingAlarm(val alarmId: Long, val options: EInkAlarmOptions)

    private val _ringingAlarm = MutableStateFlow<RingingAlarm?>(null)
    val ringingAlarm: StateFlow<RingingAlarm?> = _ringingAlarm.asStateFlow()

    private val _externalStops = MutableSharedFlow<Long>(extraBufferCapacity = 8)
    /**
     * Ids of alarms that were stopped without the alarm screen: hands-free or from the other
     * device. An open alarm screen for that alarm closes itself.
     */
    val externalStops: SharedFlow<Long> = _externalStops.asSharedFlow()

    fun signalExternalStop(alarmId: Long) {
        _externalStops.tryEmit(alarmId)
    }

    private val _ringStarts = MutableSharedFlow<RingingAlarm>(extraBufferCapacity = 8)
    /**
     * Every ring start, snooze and chain re-rings included (each goes through [start]). The
     * accessibility service uses it to bring the alarm screen forward when Android only showed a
     * heads-up notification.
     */
    val ringStarts: SharedFlow<RingingAlarm> = _ringStarts.asSharedFlow()

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var enforceJob: Job? = null

    private var originalAlarmVolume: Int? = null
    private var originalRingerMode: Int? = null
    private var originalInterruptionFilter: Int? = null

    /**
     * Call right after the ringing session started (so a custom alarm volume is already set).
     * In silent test mode only the ringing alarm is published: Do Not Disturb, ringer mode and
     * volume are left alone.
     */
    fun start(alarm: Alarm, isSilentTest: Boolean) {
        stop()
        val options = alarm.einkOptions
        val ringingAlarm = RingingAlarm(alarm.alarmId, options)
        _ringingAlarm.value = ringingAlarm
        _ringStarts.tryEmit(ringingAlarm)

        if (isSilentTest) return
        removeLeftoverImplicitDndRule()
        if (!options.isBlockVolumeDownEnabled && !options.isKeepRingerOnEnabled) return

        val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        val startVolume = audioManager.getStreamVolume(AudioManager.STREAM_ALARM)
        val floor = if (options.isKeepRingerOnEnabled) {
            maxOf(startVolume, ceil(maxVolume * KEEP_RINGER_ON_MIN_VOLUME_FRACTION).toInt())
        } else {
            startVolume
        }

        if (options.isKeepRingerOnEnabled) {
            relaxDoNotDisturb()
            forceNormalRinger()
        }
        if (startVolume < floor) {
            originalAlarmVolume = startVolume
            setAlarmVolume(floor)
        }

        // Polling instead of listening for volume broadcasts: it also catches changes made by
        // other apps and works the same on every Android version.
        enforceJob = scope.launch {
            while (isActive) {
                delay(ENFORCE_INTERVAL_MILLIS)
                if (audioManager.getStreamVolume(AudioManager.STREAM_ALARM) < floor) {
                    setAlarmVolume(floor)
                }
                if (options.isKeepRingerOnEnabled) forceNormalRinger()
            }
        }
    }

    /**
     * [stop], but only while [alarmId] is the one ringing (or nothing is). For callers acting on
     * one alarm (its screen, hands-free, sync): if another alarm took over the ring meanwhile, its
     * guards stay on.
     */
    fun stopFor(alarmId: Long) {
        val ringing = _ringingAlarm.value
        if (ringing != null && ringing.alarmId != alarmId) return
        stop()
    }

    /** Call before the ringing session stops; puts back everything [start] changed. */
    fun stop() {
        enforceJob?.cancel()
        enforceJob = null
        _ringingAlarm.value = null

        originalAlarmVolume?.let { setAlarmVolume(it) }
        originalAlarmVolume = null

        originalRingerMode?.let {
            try {
                audioManager.ringerMode = it
            } catch (_: SecurityException) {
            }
        }
        originalRingerMode = null

        originalInterruptionFilter?.let { filter ->
            try {
                notificationManager()?.setInterruptionFilter(filter)
            } catch (_: SecurityException) {
            }
        }
        originalInterruptionFilter = null
    }

    private fun forceNormalRinger() {
        val mode = audioManager.ringerMode
        if (mode == AudioManager.RINGER_MODE_NORMAL) return
        try {
            audioManager.ringerMode = AudioManager.RINGER_MODE_NORMAL
            if (originalRingerMode == null) originalRingerMode = mode
        } catch (_: SecurityException) {
            // Leaving silent mode can require Do Not Disturb access; the alarm stream still plays.
        }
    }

    /**
     * Android 15+ (this app targets 35+): an app can no longer change the user's global Do Not
     * Disturb. setInterruptionFilter only switches an implicit AutomaticZenRule owned by this app,
     * and the strictest active rule wins, so it can't relax the user's "total silence" anyway, and
     * restoring with INTERRUPTION_FILTER_NONE left that rule switched on after the alarm. So on
     * 15+ the filter is never touched.
     */
    private fun relaxDoNotDisturb() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) return
        val notificationManager = notificationManager() ?: return
        if (!notificationManager.isNotificationPolicyAccessGranted) return
        val filter = notificationManager.currentInterruptionFilter
        if (filter == NotificationManager.INTERRUPTION_FILTER_NONE) {
            try {
                notificationManager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALARMS)
                originalInterruptionFilter = filter
            } catch (_: SecurityException) {
            }
        }
    }

    /**
     * Removes the implicit Do Not Disturb rule older builds created on Android 15+ (see
     * [relaxDoNotDisturb]). It only ever holds this app's own contribution, so removing it leaves
     * the user's own Do Not Disturb as it is. No-op when there is no such rule.
     *
     * Runs at app start (off the main thread) and at each real ring start; it is a binder call.
     * Logs DND_IMPLICIT_RULE_REMOVED only when a rule was actually removed.
     */
    fun removeLeftoverImplicitDndRule() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
        val notificationManager = notificationManager() ?: return
        if (!notificationManager.isNotificationPolicyAccessGranted) return
        val ruleId = IMPLICIT_ZEN_RULE_ID_PREFIX + context.packageName
        val isRemoved = try {
            notificationManager.removeAutomaticZenRule(ruleId)
        } catch (_: Exception) {
            // SecurityException or an unexpected system answer: leave it; it's only a cleanup.
            false
        }
        if (isRemoved) AlarmEventLog.log(context, "DND_IMPLICIT_RULE_REMOVED", "id=$ruleId")
    }

    private fun setAlarmVolume(level: Int) {
        try {
            audioManager.setStreamVolume(AudioManager.STREAM_ALARM, level, 0)
        } catch (_: SecurityException) {
        }
    }

    private fun notificationManager(): NotificationManager? =
        context.getSystemService(NotificationManager::class.java)

    private companion object {
        const val KEEP_RINGER_ON_MIN_VOLUME_FRACTION = 0.7
        const val ENFORCE_INTERVAL_MILLIS = 400L

        /** AOSP ZenModeHelper: the implicit rule's id is "implicit_" + the owning package. */
        const val IMPLICIT_ZEN_RULE_ID_PREFIX = "implicit_"
    }
}
