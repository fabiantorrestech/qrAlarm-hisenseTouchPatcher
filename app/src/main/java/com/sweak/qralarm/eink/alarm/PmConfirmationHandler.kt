package com.sweak.qralarm.eink.alarm

import com.sweak.qralarm.features.add_edit_alarm.AlarmDraftHandle
import com.sweak.qralarm.features.add_edit_alarm.destinations.add_edit.AddEditAlarmUiState
import com.sweak.qralarm.features.add_edit_alarm.model.AlarmDraft
import com.sweak.qralarm.features.add_edit_alarm.util.AlarmScheduleCalculator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * E-ink fork: the editor's "did you mean AM?" flow, moved out of the upstream view model.
 * Holds no state of its own: the open dialog lives in [uiState]'s `pmConfirmation`.
 */
class PmConfirmationHandler(
    private val uiState: MutableStateFlow<AddEditAlarmUiState>,
    private val alarmDraftHandle: AlarmDraftHandle,
    private val alarmScheduleCalculator: AlarmScheduleCalculator,
    private val refreshAlarmCountdown: () -> Unit
) {
    /** Asks about a PM time instead of saving; any other time is saved straight away. */
    suspend fun saveOrAsk(draft: AlarmDraft, save: suspend (AlarmDraft) -> Unit) {
        val pmConfirmation = pmConfirmationFor(draft)
        if (pmConfirmation != null) {
            uiState.update { it.copy(pmConfirmation = pmConfirmation) }
        } else {
            save(draft)
        }
    }

    /** "Change to AM": moves the draft 12 hours earlier, then saves it. */
    suspend fun changeToAm(currentDraft: () -> AlarmDraft, save: suspend (AlarmDraft) -> Unit) {
        val pmConfirmation = uiState.value.pmConfirmation ?: return
        uiState.update { it.copy(pmConfirmation = null) }
        changeDraftTimeTo(pmConfirmation.amHourOfDay, pmConfirmation.minute)
        save(currentDraft())
    }

    /** "Keep": saves the draft as it is. */
    suspend fun keep(currentDraft: () -> AlarmDraft, save: suspend (AlarmDraft) -> Unit) {
        if (uiState.value.pmConfirmation == null) return
        uiState.update { it.copy(pmConfirmation = null) }
        save(currentDraft())
    }

    /** Back or tap outside: closes the dialog, nothing is saved. */
    fun dismiss() {
        uiState.update { it.copy(pmConfirmation = null) }
    }

    // Same draft update as AlarmTimeChanged, without the spinner debounce.
    private fun changeDraftTimeTo(hourOfDay: Int, minute: Int) {
        alarmDraftHandle.updateDraft { draft ->
            draft.copy(alarmHourOfDay = hourOfDay, alarmMinute = minute)
        }

        alarmDraftHandle.updateDraft(countsAsUnsavedChange = false) { draft ->
            draft.copy(
                onlyOnceAlarmDateInMillis = alarmScheduleCalculator.resolveOnlyOnceAlarmDateInMillis(
                    currentDateInMillis = draft.onlyOnceAlarmDateInMillis,
                    hourOfDay = hourOfDay,
                    minute = minute,
                    isDateSticky = draft.isOnlyOnceAlarmDateSticky
                )
            )
        }

        refreshAlarmCountdown()
    }
}
