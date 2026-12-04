package com.sweak.qralarm.eink.alarm

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * E-ink fork: per-alarm choice of how a code-protected alarm can be stopped. The code sheet is
 * always accepted (it's the fallback when the beacon battery dies or the earbuds go missing).
 * The sheet and the beacon can be set up from here ([onCodeSheetClicked], [onBeaconClicked]).
 */
@Composable
fun EInkDisarmMethodsSection(
    options: EInkAlarmOptions,
    isBeaconPaired: Boolean,
    codeSheetId: String?,
    onOptionsChanged: ((EInkAlarmOptions) -> EInkAlarmOptions) -> Unit,
    onCodeSheetClicked: () -> Unit,
    onBeaconClicked: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.padding(horizontal = 16.dp)) {
        Text(
            "Ways to stop this alarm",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold
        )
        MethodRow(
            title = "Code sheet",
            subtitle = "Type the code from a random cell. Always on.",
            checked = true,
            enabled = false,
            onCheckedChange = {}
        )
        MethodDetails {
            Text(
                if (codeSheetId != null) "Sheet #$codeSheetId"
                else "No sheet yet: until you make one, this alarm stops without a code.",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Bold
            )
            OutlinedButton(onClick = onCodeSheetClicked) {
                Text(if (codeSheetId != null) "Manage sheet" else "Generate / print sheet")
            }
        }
        MethodRow(
            title = "Hold on beacon",
            subtitle = if (isBeaconPaired) "Hands-free: hold the device on your BLE tag."
            else "Hands-free. No beacon paired yet.",
            checked = options.isBeaconDisarmEnabled && isBeaconPaired,
            enabled = isBeaconPaired,
            onCheckedChange = { checked ->
                onOptionsChanged { it.copy(isBeaconDisarmEnabled = checked) }
            }
        )
        MethodDetails {
            if (isBeaconPaired) {
                TextButton(onClick = onBeaconClicked) { Text("Beacon settings") }
            } else {
                OutlinedButton(onClick = onBeaconClicked) { Text("Pair beacon") }
            }
        }
        MethodRow(
            title = "Plug in wired earbuds",
            subtitle = "Hands-free, weak: keep them in another room.",
            checked = options.isHeadphoneDisarmEnabled,
            enabled = true,
            onCheckedChange = { checked ->
                onOptionsChanged { it.copy(isHeadphoneDisarmEnabled = checked) }
            }
        )
        Text(
            "Emergency task: set in Advanced settings below.",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(bottom = 12.dp)
        )
    }
}

/** Status and setup button under a method, lined up with its title (past the checkbox). */
@Composable
private fun MethodDetails(content: @Composable () -> Unit) {
    // Checkbox without its own click handler: 20 dp box + 2 dp padding each side, then 8 dp gap.
    Column(modifier = Modifier.padding(start = 32.dp, bottom = 4.dp)) {
        content()
    }
}

@Composable
private fun MethodRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = onCheckedChange
            )
            .padding(vertical = 4.dp)
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Column(modifier = Modifier.padding(start = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
            Text(subtitle, style = MaterialTheme.typography.bodySmall)
        }
    }
}
