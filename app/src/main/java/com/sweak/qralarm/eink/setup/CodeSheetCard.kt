package com.sweak.qralarm.eink.setup

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sweak.qralarm.eink.LocalDeviceHasCamera

/**
 * The printed code sheet: generate, save as PDF / PNG. Shown on the setup screen and on its own
 * page opened from the alarm editor. Holds its own file-save launchers and "replace?" dialog.
 */
@Composable
fun CodeSheetCard(
    viewModel: CodeSheetBeaconViewModel,
    title: String = "1. Printed code sheet"
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val hasCamera = LocalDeviceHasCamera.current

    val savePdfLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri -> if (uri != null) viewModel.exportPdf(uri) }

    val savePngLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("image/png")
    ) { uri -> if (uri != null) viewModel.exportPng(uri) }

    SetupCard(title = title) {
        Text(
            "Alarms that need a code ask for the 8-digit code in one random cell " +
                    "(like \"C14\") of a printed 4 x 4 in sheet with 80 codes."
        )
        Text(
            text = when {
                state.sheetId != null ->
                    "Active sheet: #${state.sheetId} (created ${state.sheetCreatedText})"
                hasCamera ->
                    "No sheet yet. Alarms set to the code sheet ask for the QR code " +
                            "until you make one or the paired device sends its sheet."
                else ->
                    "No sheet yet. Alarms can be stopped without a code until you make one."
            },
            fontWeight = FontWeight.Bold
        )
        Text(
            "⚠ Don't screenshot or photograph the codes - you'd only be cheating " +
                    "yourself. Print the PDF, cut it out, keep it in another room, and " +
                    "delete the file from this device afterwards.",
            fontWeight = FontWeight.Bold
        )
        Text(
            "With a home server, paired devices share one sheet: it's sent encrypted " +
                    "through the server, and a new sheet made on either device replaces it on " +
                    "both. Without one, each device keeps its own sheet."
        )
        Button(onClick = viewModel::onGenerateClicked, modifier = Modifier.fillMaxWidth()) {
            Text(if (state.sheetId == null) "Generate code sheet" else "Generate a new sheet")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    if (viewModel.canExport()) {
                        savePdfLauncher.launch(viewModel.suggestedFileName("pdf"))
                    }
                },
                modifier = Modifier.weight(1f)
            ) { Text("Save PDF") }
            OutlinedButton(
                onClick = {
                    if (viewModel.canExport()) {
                        savePngLauncher.launch(viewModel.suggestedFileName("png"))
                    }
                },
                modifier = Modifier.weight(1f)
            ) { Text("Save PNG") }
        }
        state.sheetMessage?.let { Text(it, fontWeight = FontWeight.Bold) }
    }

    if (state.isGenerateConfirmVisible) {
        AlertDialog(
            onDismissRequest = viewModel::onGenerateDismissed,
            title = { Text(if (state.sheetId == null) "Generate code sheet?" else "Replace sheet #${state.sheetId}?") },
            text = {
                Text(
                    (if (state.sheetId != null) {
                        "Your current printout will stop working, on the paired device too. "
                    } else {
                        ""
                    }) +
                            "Next you'll choose where to save the printable PDF. Print it at " +
                            "100% scale and don't keep photos or screenshots of it."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.onGenerateConfirmed { sheetId ->
                        savePdfLauncher.launch(viewModel.suggestedFileName("pdf", sheetId))
                    }
                }) { Text("Generate") }
            },
            dismissButton = {
                TextButton(onClick = viewModel::onGenerateDismissed) { Text("Cancel") }
            }
        )
    }
}
