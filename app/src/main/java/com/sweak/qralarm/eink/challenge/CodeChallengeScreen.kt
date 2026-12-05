package com.sweak.qralarm.eink.challenge

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sweak.qralarm.core.designsystem.icon.QRAlarmIcons
import com.sweak.qralarm.core.ui.compose_util.ObserveAsEvents
import com.sweak.qralarm.eink.EInkFork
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
                .consumeWindowInsets(paddingValues)
        ) {
            when {
                state.isLoading -> Unit

                !state.hasCodeSheet -> NoSheetContent(
                    isDisarming = state.isDisarming,
                    onStopWithoutSheet = onStopWithoutSheet,
                    onEmergencyClicked = onEmergencyClicked
                )

                // No scrolling: everything, keypad included, must fit on one screen, because a
                // half-asleep user won't think of scrolling to a hidden keypad row.
                else -> BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        // Keeps the keypad off the gesture / navigation bar. Some devices (the
                        // Hisense Touch) report no bottom inset, so keep a fixed minimum gap too.
                        .windowInsetsPadding(
                            WindowInsets.navigationBars
                                .union(WindowInsets.mandatorySystemGestures)
                                .union(WindowInsets(bottom = MIN_BOTTOM_GAP))
                                .only(WindowInsetsSides.Bottom)
                        )
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    val keyHeight = keyHeightFor(availableHeight = maxHeight)

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        Text(
                            text = "Type the code printed in cell",
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center
                        )
                        // Takes whatever height the rest leaves, so it shrinks before the keypad does:
                        CellLabel(
                            cell = state.cell ?: "",
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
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
                            lineHeight = 44.sp,
                            textAlign = TextAlign.Center
                        )

                        // Always two lines tall, so a message appearing never moves the keypad:
                        Text(
                            text = state.message ?: if (state.isDisarming) "Correct. Stopping…" else "",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                            minLines = 2,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )

                        Keypad(
                            enabled = !state.isDisarming,
                            keyHeight = keyHeight,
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
}

private fun displayedInput(input: String): String {
    val padded = input.padEnd(CodeSheet.CODE_LENGTH, '_')
    return padded.substring(0, 4) + " " + padded.substring(4)
}

/** Gap kept above the screen's bottom edge even when the device reports no gesture/nav inset. */
private val MIN_BOTTOM_GAP = 32.dp

private val KEY_GAP = 8.dp
private val MIN_KEY_HEIGHT = 56.dp
private val MAX_KEY_HEIGHT = 72.dp

/**
 * Height the rest of the screen needs (prompt, cell details, code slots, two-line message,
 * "New cell" row, gaps) plus a minimum for the cell label: ~300 dp at font scale 1.
 */
private val NON_KEYPAD_HEIGHT = 300.dp

/**
 * Key height for the space the challenge has: large keys where there is room, never under
 * [MIN_KEY_HEIGHT] (sleepy fingers on e-ink). The cell label absorbs the rest.
 */
private fun keyHeightFor(availableHeight: Dp): Dp {
    val forKeys = availableHeight - NON_KEYPAD_HEIGHT - KEY_GAP * 3
    return (forKeys / 4).coerceIn(MIN_KEY_HEIGHT, MAX_KEY_HEIGHT)
}

/** The big cell name ("A12"), sized to the height it is given, up to 72 sp. */
@Composable
private fun CellLabel(cell: String, modifier: Modifier = Modifier) {
    BoxWithConstraints(contentAlignment = Alignment.Center, modifier = modifier) {
        val fontSize = with(LocalDensity.current) { (maxHeight * 0.7f).toSp() }
            .value.coerceIn(20f, 72f).sp
        Text(
            text = cell,
            fontSize = fontSize,
            lineHeight = fontSize * 1.15f,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun Keypad(
    enabled: Boolean,
    keyHeight: Dp,
    onDigit: (Char) -> Unit,
    onBackspace: () -> Unit,
    onClear: () -> Unit
) {
    val rows = listOf("123", "456", "789")
    Column(
        verticalArrangement = Arrangement.spacedBy(KEY_GAP),
        modifier = Modifier.widthIn(max = 420.dp)
    ) {
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                row.forEach { digit ->
                    KeypadKey(label = digit.toString(), enabled = enabled, height = keyHeight, modifier = Modifier.weight(1f)) {
                        onDigit(digit)
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            KeypadKey(label = "Clear", enabled = enabled, height = keyHeight, modifier = Modifier.weight(1f), onClick = onClear)
            KeypadKey(label = "0", enabled = enabled, height = keyHeight, modifier = Modifier.weight(1f)) { onDigit('0') }
            KeypadKey(label = "⌫", enabled = enabled, height = keyHeight, modifier = Modifier.weight(1f), onClick = onBackspace)
        }
    }
}

@Composable
private fun KeypadKey(
    label: String,
    enabled: Boolean,
    height: Dp,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(2.dp, MaterialTheme.colorScheme.onSurface),
        modifier = modifier.height(height)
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
            text = "Generate and print one in Menu → " +
                    "${if (EInkFork.IS_EINK_DEVICE) "E-ink device setup" else "Device setup"}. " +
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
