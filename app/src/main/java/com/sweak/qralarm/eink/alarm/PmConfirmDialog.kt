package com.sweak.qralarm.eink.alarm

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.sweak.qralarm.core.designsystem.theme.isQRAlarmTheme
import com.sweak.qralarm.core.designsystem.theme.space
import com.sweak.qralarm.core.ui.getTimeString
import kotlinx.coroutines.delay

/** Seconds both buttons stay disabled, so a reflex tap cannot confirm the wrong time. */
private const val BUTTON_LOCK_SECONDS = 5

/** E-ink fork: the part of the day under the editor's time picker, e.g. "in the morning". */
@Composable
fun TimeOfDayText(hourOfDay: Int, modifier: Modifier = Modifier) {
    Text(
        text = timeOfDayLabel(hourOfDay),
        style = MaterialTheme.typography.titleMedium,
        textAlign = TextAlign.Center,
        modifier = modifier.fillMaxWidth()
    )
}

/**
 * E-ink fork: asks before a PM alarm is saved. Both buttons are locked for [BUTTON_LOCK_SECONDS]
 * with a once-per-second countdown (no animation, for the e-paper panel). Back or a tap outside
 * closes the dialog without saving.
 */
@Composable
fun PmConfirmDialog(
    confirmation: PmConfirmation,
    onChangeToAm: () -> Unit,
    onKeep: () -> Unit,
    onDismissRequest: () -> Unit
) {
    val is24HourFormat = DateFormat.is24HourFormat(LocalContext.current)
    val pmTime = getTimeString(confirmation.hourOfDay, confirmation.minute, is24HourFormat)
    val amTime = getTimeString(confirmation.amHourOfDay, confirmation.minute, is24HourFormat)
    val label = timeOfDayLabel(confirmation.hourOfDay)
    val title = if (confirmation.hourOfDay in 12..17) "Ring in the afternoon?" else "Ring at night?"

    var secondsLeft by remember(confirmation) { mutableIntStateOf(BUTTON_LOCK_SECONDS) }

    LaunchedEffect(confirmation) {
        while (secondsLeft > 0) {
            delay(1000L)
            secondsLeft -= 1
        }
    }

    val areButtonsEnabled = secondsLeft == 0
    val countdownSuffix = if (areButtonsEnabled) "" else " ($secondsLeft)"

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = true)
    ) {
        Surface(
            color = with(MaterialTheme) {
                if (isQRAlarmTheme) colorScheme.surfaceContainerHighest else colorScheme.surface
            },
            modifier = Modifier.clip(MaterialTheme.shapes.medium)
        ) {
            Column(
                modifier = Modifier
                    .wrapContentSize()
                    .padding(all = MaterialTheme.space.medium)
            ) {
                Text(text = title, style = MaterialTheme.typography.titleLarge)

                Text(
                    text = "This alarm rings at $pmTime, $label. Most alarms are in the morning.",
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(top = MaterialTheme.space.small)
                )

                Spacer(modifier = Modifier.height(MaterialTheme.space.medium))

                PmConfirmButton(
                    text = "Change to $amTime$countdownSuffix",
                    isEnabled = areButtonsEnabled,
                    onClick = onChangeToAm
                )

                Spacer(modifier = Modifier.height(MaterialTheme.space.small))

                PmConfirmButton(
                    text = "Keep $pmTime$countdownSuffix",
                    isEnabled = areButtonsEnabled,
                    onClick = onKeep
                )
            }
        }
    }
}

@Composable
private fun PmConfirmButton(text: String, isEnabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = isEnabled,
        // Keep the countdown label fully legible: greyed text dithers badly on e-paper.
        colors = ButtonDefaults.outlinedButtonColors(
            disabledContentColor = MaterialTheme.colorScheme.onSurface
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(text = text, modifier = Modifier.padding(MaterialTheme.space.xSmall))
    }
}
