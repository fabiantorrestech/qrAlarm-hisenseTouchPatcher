package com.sweak.qralarm.eink.challenge

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sweak.qralarm.core.domain.alarm.AlarmsRepository
import com.sweak.qralarm.core.domain.alarm.DismissAlarm
import com.sweak.qralarm.eink.EInkFork
import com.sweak.qralarm.eink.codesheet.CodeChallengePicker
import com.sweak.qralarm.eink.codesheet.CodeSheet
import com.sweak.qralarm.eink.settings.EInkSettingsRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CodeChallengeState(
    val isLoading: Boolean = true,
    val hasCodeSheet: Boolean = true,
    val sheetId: String? = null,
    val cell: String? = null,
    val input: String = "",
    val wrongAttempts: Int = 0,
    val message: String? = null,
    val isDisarming: Boolean = false,
    val isEmergencyAvailable: Boolean = false
)

sealed interface CodeChallengeEvent {
    data object Disarmed : CodeChallengeEvent
}

@HiltViewModel(assistedFactory = CodeChallengeViewModel.Factory::class)
class CodeChallengeViewModel @AssistedInject constructor(
    @Assisted private val idOfAlarm: Long,
    @Assisted private val isDisablingBeforeAlarmFired: Boolean,
    private val dismissAlarm: DismissAlarm,
    private val alarmsRepository: AlarmsRepository,
    private val settings: EInkSettingsRepository
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(idOfAlarm: Long, isDisablingBeforeAlarmFired: Boolean): CodeChallengeViewModel
    }

    private var sheet: CodeSheet? = null

    private val _state = MutableStateFlow(CodeChallengeState())
    val state = _state.asStateFlow()

    private val eventsChannel = Channel<CodeChallengeEvent>()
    val events = eventsChannel.receiveAsFlow()

    init {
        viewModelScope.launch {
            val isEmergencyAvailable = !isDisablingBeforeAlarmFired &&
                    alarmsRepository.getAlarm(alarmId = idOfAlarm)?.isEmergencyTaskEnabled == true
            _state.update { it.copy(isEmergencyAvailable = isEmergencyAvailable) }

            val loadedSheet = settings.codeSheet.first()
            sheet = loadedSheet

            if (loadedSheet == null) {
                _state.update { it.copy(isLoading = false, hasCodeSheet = false) }
            } else {
                _state.update { it.copy(isLoading = false, sheetId = loadedSheet.shortId) }
                askNewCell(message = null)
            }
        }
    }

    fun onDigit(digit: Char) {
        _state.update {
            if (it.isDisarming || it.input.length >= CodeSheet.CODE_LENGTH) it
            else it.copy(input = it.input + digit, message = null)
        }
        if (_state.value.input.length == CodeSheet.CODE_LENGTH) submit()
    }

    fun onBackspace() {
        _state.update { it.copy(input = it.input.dropLast(1)) }
    }

    fun onClear() {
        _state.update { it.copy(input = "") }
    }

    fun submit() {
        val currentSheet = sheet ?: return
        val currentState = _state.value
        val cell = currentState.cell ?: return
        if (currentState.isDisarming) return

        val expected = currentSheet.codeAt(cell)
        val typed = CodeSheet.normalizeInput(currentState.input)

        if (expected != null && typed == expected) {
            _state.update { it.copy(isDisarming = true, message = null) }
            viewModelScope.launch {
                dismissAlarm(
                    alarmId = idOfAlarm,
                    reason = if (isDisablingBeforeAlarmFired) {
                        DismissAlarm.Reason.CodeScannedBeforeAlarmFired
                    } else {
                        DismissAlarm.Reason.CodeScanned
                    }
                )
                eventsChannel.send(CodeChallengeEvent.Disarmed)
            }
            return
        }

        val wrongAttempts = currentState.wrongAttempts + 1
        if (wrongAttempts >= EInkFork.WRONG_ATTEMPTS_BEFORE_NEW_CELL) {
            viewModelScope.launch {
                askNewCell(message = "Too many wrong codes. Here's a new cell.")
            }
        } else {
            _state.update {
                it.copy(
                    input = "",
                    wrongAttempts = wrongAttempts,
                    message = "Wrong code for $cell. Check the row and column."
                )
            }
        }
    }

    /** Lets the user skip a cell that is unreadable on their printout. Counts as a used cell. */
    fun onSkipCell() {
        viewModelScope.launch { askNewCell(message = null) }
    }

    /** Only offered when no code sheet exists yet, so an alarm can never be impossible to stop. */
    fun onStopWithoutSheet() {
        if (sheet != null || _state.value.isDisarming) return
        _state.update { it.copy(isDisarming = true) }
        viewModelScope.launch {
            dismissAlarm(
                alarmId = idOfAlarm,
                reason = if (isDisablingBeforeAlarmFired) {
                    DismissAlarm.Reason.CodeScannedBeforeAlarmFired
                } else {
                    DismissAlarm.Reason.CodeScanned
                }
            )
            eventsChannel.send(CodeChallengeEvent.Disarmed)
        }
    }

    private suspend fun askNewCell(message: String?) {
        val currentSheet = sheet ?: return
        val recent = settings.getRecentCells()
        val cell = CodeChallengePicker.pickCell(
            sheet = currentSheet,
            recentCells = recent,
            avoidCount = EInkFork.RECENT_CELLS_TO_AVOID,
            currentCell = _state.value.cell
        )
        settings.setRecentCells(
            CodeChallengePicker.appendRecent(recent, cell, keep = EInkFork.RECENT_CELLS_TO_AVOID)
        )
        _state.update {
            it.copy(cell = cell, input = "", wrongAttempts = 0, message = message)
        }
    }
}
