package com.sweak.qralarm.eink.dismiss

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.sweak.qralarm.core.domain.alarm.AlarmsRepository
import com.sweak.qralarm.eink.DeviceProfile
import com.sweak.qralarm.eink.alarm.DismissMethod
import com.sweak.qralarm.eink.challenge.CodeChallengeScreen
import com.sweak.qralarm.eink.settings.EInkSettingsRepository
import com.sweak.qralarm.features.disable_alarm_scanner.DisableAlarmScannerScreen
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Picks how this alarm is stopped on this device: the QR scanner, the code sheet challenge, or
 * the scanner with a "Use code sheet instead" button (either). Without a camera it is always the
 * code sheet.
 */
@Composable
fun DisableAlarmHost(
    idOfAlarm: Long,
    isDisablingBeforeAlarmFired: Boolean,
    onAlarmDisabled: (uriStringToTryToOpen: String?) -> Unit,
    onCloseClicked: () -> Unit,
    onEmergencyClicked: (() -> Unit)? = null
) {
    val viewModel = hiltViewModel<DisableAlarmHostViewModel, DisableAlarmHostViewModel.Factory> {
        it.create(idOfAlarm)
    }
    val method by viewModel.method.collectAsStateWithLifecycle()
    var isShowingCodeSheet by rememberSaveable { mutableStateOf(false) }

    when (method) {
        null -> Unit // Resolves within a frame or two.

        DismissMethod.CODE_SHEET -> CodeChallengeScreen(
            idOfAlarm = idOfAlarm,
            isDisablingBeforeAlarmFired = isDisablingBeforeAlarmFired,
            onAlarmDisabled = onAlarmDisabled,
            onCloseClicked = onCloseClicked,
            onEmergencyClicked = onEmergencyClicked
        )

        DismissMethod.QR -> DisableAlarmScannerScreen(
            idOfAlarm = idOfAlarm,
            isDisablingBeforeAlarmFired = isDisablingBeforeAlarmFired,
            onAlarmDisabled = onAlarmDisabled,
            onCloseClicked = onCloseClicked
        )

        DismissMethod.EITHER -> if (isShowingCodeSheet) {
            CodeChallengeScreen(
                idOfAlarm = idOfAlarm,
                isDisablingBeforeAlarmFired = isDisablingBeforeAlarmFired,
                onAlarmDisabled = onAlarmDisabled,
                // Back from the sheet returns to the scanner.
                onCloseClicked = { isShowingCodeSheet = false },
                onEmergencyClicked = onEmergencyClicked
            )
        } else {
            Box(modifier = Modifier.fillMaxSize()) {
                DisableAlarmScannerScreen(
                    idOfAlarm = idOfAlarm,
                    isDisablingBeforeAlarmFired = isDisablingBeforeAlarmFired,
                    onAlarmDisabled = onAlarmDisabled,
                    onCloseClicked = onCloseClicked
                )
                Button(
                    onClick = { isShowingCodeSheet = true },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 32.dp)
                ) {
                    Text("Use code sheet instead")
                }
            }
        }
    }
}

@HiltViewModel(assistedFactory = DisableAlarmHostViewModel.Factory::class)
class DisableAlarmHostViewModel @AssistedInject constructor(
    @Assisted private val idOfAlarm: Long,
    private val alarmsRepository: AlarmsRepository,
    private val deviceProfile: DeviceProfile,
    private val settings: EInkSettingsRepository
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(idOfAlarm: Long): DisableAlarmHostViewModel
    }

    private val _method = MutableStateFlow<DismissMethod?>(null)
    val method = _method.asStateFlow()

    init {
        viewModelScope.launch {
            val hasCamera = deviceProfile.currentHasCamera()
            val options = alarmsRepository.getAlarm(alarmId = idOfAlarm)?.einkOptions
            val method = when {
                options != null -> DeviceProfile.effectiveMethod(options, hasCamera)
                // Alarm gone: show whatever this device can always use.
                hasCamera -> DismissMethod.QR
                else -> DismissMethod.CODE_SHEET
            }
            // With a camera but no code sheet yet, the sheet screen would offer "stop without a
            // sheet": scan the QR code instead, so picking the sheet never makes stopping easier.
            val hasCodeSheet = settings.codeSheet.first() != null
            _method.value = if (hasCamera && !hasCodeSheet) DismissMethod.QR else method
        }
    }
}
