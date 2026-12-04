package com.sweak.qralarm.eink.alarm

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import com.sweak.qralarm.core.designsystem.component.QRAlarmRadioButton
import com.sweak.qralarm.core.designsystem.theme.space

/**
 * Alarm editor, devices with a camera: how this alarm is stopped on this device. Stays on this
 * device; the paired device picks its own (doc/adr/0002).
 */
@Composable
fun DismissMethodSection(
    method: DismissMethod,
    hasCodeSheet: Boolean,
    onMethodChanged: (DismissMethod) -> Unit
) {
    Column(modifier = Modifier.padding(vertical = MaterialTheme.space.small)) {
        Text(
            text = "Stop it on this device with",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(horizontal = MaterialTheme.space.medium)
        )

        MethodOption("QR code", DismissMethod.QR, method, onMethodChanged)
        MethodOption("Code sheet", DismissMethod.CODE_SHEET, method, onMethodChanged)
        MethodOption("Either one", DismissMethod.EITHER, method, onMethodChanged)

        if (method.acceptsCodeSheet && !hasCodeSheet) {
            Text(
                text = "No code sheet on this device yet. Generate one in Menu → Device " +
                        "setup, or pair with the Touch to receive its sheet. Until then this " +
                        "alarm asks for the QR code.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = MaterialTheme.space.medium)
            )
        }
    }
}

@Composable
private fun MethodOption(
    title: String,
    option: DismissMethod,
    selected: DismissMethod,
    onMethodChanged: (DismissMethod) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .selectable(
                selected = option == selected,
                role = Role.RadioButton,
                onClick = { onMethodChanged(option) }
            )
            .padding(horizontal = MaterialTheme.space.small)
    ) {
        QRAlarmRadioButton(selected = option == selected, onClick = null)
        Text(text = title, style = MaterialTheme.typography.bodyLarge)
    }
}
