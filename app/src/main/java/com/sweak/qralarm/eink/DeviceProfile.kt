package com.sweak.qralarm.eink

import androidx.compose.runtime.staticCompositionLocalOf
import com.sweak.qralarm.eink.alarm.DismissMethod
import com.sweak.qralarm.eink.alarm.EInkAlarmOptions
import com.sweak.qralarm.eink.settings.EInkSettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What this device can do to stop an alarm. The user answers "does this device have a camera you
 * use to scan QR codes?" once (the first-run prompt); until then the build's default applies:
 * no camera on the e-ink build, a camera on the phone build.
 *
 * No camera: alarms that require a code are stopped with the printed code sheet (plus the beacon /
 * earbuds extras). Camera: each alarm picks QR code, code sheet or either.
 */
@Singleton
class DeviceProfile @Inject constructor(
    private val settings: EInkSettingsRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The stored answer, or null while the user hasn't been asked yet. */
    val hasCameraAnswer: Flow<Boolean?> = settings.hasCameraAnswer

    /** The answer, falling back to the build's default. */
    val hasCamera: StateFlow<Boolean> = settings.hasCameraAnswer
        .map { it ?: EInkFork.USES_CAMERA }
        .stateIn(scope, SharingStarted.Eagerly, EInkFork.USES_CAMERA)

    suspend fun setHasCamera(hasCamera: Boolean) = settings.setHasCamera(hasCamera)

    /** Reads the stored answer; use where the first value matters (e.g. a ringing alarm). */
    suspend fun currentHasCamera(): Boolean =
        settings.hasCameraAnswer.first() ?: EInkFork.USES_CAMERA

    companion object {
        /** The method that actually applies on a device: without a camera it is always the sheet. */
        fun effectiveMethod(options: EInkAlarmOptions, hasCamera: Boolean): DismissMethod =
            if (hasCamera) options.dismissMethod else DismissMethod.CODE_SHEET
    }
}

/** [DeviceProfile.hasCamera] for composables; provided by MainActivity and AlarmActivity. */
val LocalDeviceHasCamera = staticCompositionLocalOf { EInkFork.USES_CAMERA }
