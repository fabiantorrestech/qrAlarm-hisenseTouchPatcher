package com.sweak.qralarm.eink.challenge

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sweak.qralarm.core.designsystem.icon.QRAlarmIcons
import com.sweak.qralarm.core.ui.compose_util.ObserveAsEvents
import com.sweak.qralarm.eink.codesheet.CodeSheet
import com.sweak.qralarm.eink.disarm.LocalHandsFreeHint

/**
 * Replaces the QR scanner on this camera-less fork: asks for the code printed in one random cell
 * of the user's code sheet. Built for e-ink: no animation, big black-on-white targets, no IME.
 */
@Composable
fun CodeChallengeScreen(
    idOfAlarm: Long,
    isDisablingBeforeAlarmFired: Boolean,
    onAlarmDisabled: (uriStringToTryToOpen: String?) -> Unit,
    onCloseClicked: () -> Unit,
    onEmergencyClicked: (() -> Unit)? = null
) {
    val viewModel = hiltViewModel<CodeChallengeViewModel, CodeChallengeViewModel.Factory> {
        it.create(
            idOfAlarm = idOfAlarm,
            isDisablingBeforeAlarmFired = isDisablingBeforeAlarmFired
        )
    }
    val state by viewModel.state.collectAsStateWithLifecycle()

    ObserveAsEvents(flow = viewModel.events) { event ->
        when (event) {
            is CodeChallengeEvent.Disarmed -> onAlarmDisabled(null)
        }
    }

    CodeChallengeContent(
        state = state,
        onDigit = viewModel::onDigit,
        onBackspace = viewModel::onBackspace,
        onClear = viewModel::onClear,
        onSkipCell = viewModel::onSkipCell,
        onStopWithoutSheet = viewModel::onStopWithoutSheet,
        onCloseClicked = onCloseClicked,
        // Respect the alarm's own "emergency task" setting, like upstream's AlarmScreen does:
        onEmergencyClicked = onEmergencyClicked.takeIf { state.isEmergencyAvailable }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CodeChallengeContent(
    state: CodeChallengeState,
    onDigit: (Char) -> Unit,
    onBackspace: () -> Unit,
    onClear: () -> Unit,
    onSkipCell: () -> Unit,
    onStopWithoutSheet: () -> Unit,
    onCloseClicked: () -> Unit,
    onEmergencyClicked: (() -> Unit)?
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = "Enter code", style = MaterialTheme.typography.titleLarge) },
                navigationIcon = {
                    IconButton(onClick = onCloseClicked) {
                        Icon(imageVector = QRAlarmIcons.Close, contentDescription = "Close")
                    }
                }
            )
        }
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            when {
                state.isLoading -> Unit

                !state.hasCodeSheet -> NoSheetContent(
                    isDisarming = state.isDisarming,
                    onStopWithoutSheet = onStopWithoutSheet,
                    onEmergencyClicked = onEmergencyClicked
                )

                else -> Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = "Type the code printed in cell",
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = state.cell ?: "",
                        fontSize = 72.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = "Column ${state.cell?.take(1) ?: ""}, row ${state.cell?.drop(1) ?: ""}" +
                                (state.sheetId?.let { " · sheet #$it" } ?: ""),
                        style = MaterialTheme.typography.bodyLarge,
                        textAlign = TextAlign.Center
                    )

                    // Beacon / earbuds keep listening on this screen too:
                    LocalHandsFreeHint.current?.let { hint ->
                        Text(
                            text = "$hint, or type the code.",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center
                        )
                    }

                    Text(
                        text = displayedInput(state.input),
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 40.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )

                    Text(
                        text = state.message ?: if (state.isDisarming) "Correct. Stopping…" else " ",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )

                    Keypad(
                        enabled = !state.isDisarming,
                        onDigit = onDigit,
                        onBackspace = onBackspace,
                        onClear = onClear
                    )

                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        TextButton(onClick = onSkipCell, enabled = !state.isDisarming) {
                            Text(text = "Can't read it? New cell")
                        }
                        if (onEmergencyClicked != null) {
                            TextButton(onClick = onEmergencyClicked, enabled = !state.isDisarming) {
                                Text(text = "Emergency")
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun displayedInput(input: String): String {
    val padded = input.padEnd(CodeSheet.CODE_LENGTH, '_')
    return padded.substring(0, 4) + " " + padded.substring(4)
}

@Composable
private fun Keypad(
    enabled: Boolean,
    onDigit: (Char) -> Unit,
    onBackspace: () -> Unit,
    onClear: () -> Unit
) {
    val rows = listOf("123", "456", "789")
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.widthIn(max = 420.dp)
    ) {
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                row.forEach { digit ->
                    KeypadKey(label = digit.toString(), enabled = enabled, modifier = Modifier.weight(1f)) {
                        onDigit(digit)
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            KeypadKey(label = "Clear", enabled = enabled, modifier = Modifier.weight(1f), onClick = onClear)
            KeypadKey(label = "0", enabled = enabled, modifier = Modifier.weight(1f)) { onDigit('0') }
            KeypadKey(label = "⌫", enabled = enabled, modifier = Modifier.weight(1f), onClick = onBackspace)
        }
    }
}

@Composable
private fun KeypadKey(
    label: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(2.dp, MaterialTheme.colorScheme.onSurface),
        modifier = modifier.height(72.dp)
    ) {
        Text(
            text = label,
            fontSize = if (label.length == 1) 32.sp else 18.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun NoSheetContent(
    isDisarming: Boolean,
    onStopWithoutSheet: () -> Unit,
    onEmergencyClicked: (() -> Unit)?
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp)
    ) {
        Text(
            text = "No code sheet yet",
            style = MaterialTheme.typography.headlineMedium,
            textAlign = TextAlign.Center
        )
        Text(
            text = "Generate and print one in Menu → E-ink device setup. " +
                    "Until then this alarm can be stopped without a code.",
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center
        )
        Button(onClick = onStopWithoutSheet, enabled = !isDisarming) {
            Text(text = "Stop alarm", fontSize = 22.sp)
        }
        if (onEmergencyClicked != null) {
            TextButton(onClick = onEmergencyClicked, enabled = !isDisarming) {
                Text(text = "Emergency")
            }
        }
    }
}
