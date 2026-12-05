package com.sweak.qralarm.features.add_edit_alarm.destinations.special

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sweak.qralarm.R
import com.sweak.qralarm.core.designsystem.icon.QRAlarmIcons
import com.sweak.qralarm.core.designsystem.theme.space
import com.sweak.qralarm.core.ui.compose_util.OnResume
import com.sweak.qralarm.core.ui.components.ToggleSetting
import com.sweak.qralarm.eink.alarm.EInkAlarmEditorViewModel
import com.sweak.qralarm.eink.alarm.EInkAlarmOptions
import com.sweak.qralarm.features.add_edit_alarm.AlarmDraftHandle

/**
 * E-ink fork: upstream only shows these as QRAlarm Pro teasers. Here they work, per alarm, and
 * are stored in the alarm's EInkAlarmOptions.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpecialAlarmSettingsScreen(
    alarmDraftHandle: AlarmDraftHandle,
    onCancelClicked: () -> Unit
) {
    val draft by alarmDraftHandle.draft.collectAsStateWithLifecycle()
    val options = draft.einkOptions
    val editorViewModel = hiltViewModel<EInkAlarmEditorViewModel>()
    val device by editorViewModel.deviceState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    OnResume { editorViewModel.refresh() }

    fun update(transform: (EInkAlarmOptions) -> EInkAlarmOptions) {
        alarmDraftHandle.updateDraft { it.withEInkOptions(transform) }
    }

    fun openSettings(action: String, withPackage: Boolean = false) {
        try {
            context.startActivity(Intent(action).apply {
                if (withPackage) data = "package:${context.packageName}".toUri()
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "Couldn't open that settings page", Toast.LENGTH_SHORT).show()
        }
    }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.special_settings),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onCancelClicked) {
                        Icon(
                            imageVector = QRAlarmIcons.BackArrow,
                            contentDescription =
                                stringResource(R.string.content_description_back_arrow_icon)
                        )
                    }
                }
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
        ) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = MaterialTheme.space.medium,
                        vertical = MaterialTheme.space.mediumLarge
                    )
            ) {
                ToggleSetting(
                    isChecked = options.isDoNotLeaveEnabled,
                    onCheckedChange = { checked -> update { it.copy(isDoNotLeaveEnabled = checked) } },
                    title = stringResource(R.string.do_not_leave_alarm),
                    description = stringResource(R.string.do_not_leave_alarm_description)
                )
                Divider()
                ToggleSetting(
                    isChecked = options.isPowerOffGuardEnabled,
                    onCheckedChange = { checked -> update { it.copy(isPowerOffGuardEnabled = checked) } },
                    title = stringResource(R.string.power_off_guard),
                    description = stringResource(R.string.power_off_guard_description) +
                            " Closes the power menu while this alarm rings. Your device's " +
                            "power menu may differ, so test it once."
                )
                Divider()
                ToggleSetting(
                    isChecked = options.isBlockVolumeDownEnabled,
                    onCheckedChange = { checked -> update { it.copy(isBlockVolumeDownEnabled = checked) } },
                    title = stringResource(R.string.block_volume_down),
                    description = stringResource(R.string.block_volume_down_description)
                )
                Divider()
                ToggleSetting(
                    isChecked = options.isKeepRingerOnEnabled,
                    onCheckedChange = { checked -> update { it.copy(isKeepRingerOnEnabled = checked) } },
                    title = stringResource(R.string.keep_ringer_on),
                    description = stringResource(R.string.keep_ringer_on_description) +
                            " Also keeps the alarm volume at 70% or more and gets through " +
                            "Do Not Disturb."
                )
            }

            // What the chosen options need from the system, with one-tap fixes:
            val needsAccessibility = options.needsAccessibilityService &&
                    !device.isAccessibilityServiceEnabled
            val needsDnd = options.isKeepRingerOnEnabled && !device.hasDndAccess
            val needsOverlay = options.isDoNotLeaveEnabled && !device.canDrawOverlays
            if (needsAccessibility || needsDnd || needsOverlay) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = MaterialTheme.space.medium)
                ) {
                    Column(modifier = Modifier.padding(MaterialTheme.space.medium)) {
                        Text("Needs your permission", fontWeight = FontWeight.Bold)
                        if (needsAccessibility) {
                            Text("• Accessibility: turn on \"${stringResource(R.string.eink_accessibility_label)}\" (closes the power menu, brings the alarm back).")
                        }
                        if (needsOverlay) Text("• Display over other apps (brings the alarm back).")
                        if (needsDnd) Text("• Do Not Disturb access (keeps the alarm audible).")
                        if (device.isShizukuReady) {
                            OutlinedButton(
                                onClick = editorViewModel::fixWithShizuku,
                                enabled = !device.isFixing,
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Allow all with Shizuku") }
                        }
                        if (needsAccessibility) {
                            OutlinedButton(
                                onClick = { openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS) },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Open Accessibility settings") }
                        }
                        if (needsOverlay) {
                            OutlinedButton(
                                onClick = {
                                    openSettings(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, withPackage = true)
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Open \"Display over other apps\"") }
                        }
                        if (needsDnd) {
                            OutlinedButton(
                                onClick = { openSettings(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS) },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Open Do Not Disturb access") }
                        }
                        device.fixMessage?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Divider() {
    HorizontalDivider(
        thickness = 1.dp,
        color = LocalContentColor.current,
        modifier = Modifier.padding(horizontal = MaterialTheme.space.medium)
    )
}
