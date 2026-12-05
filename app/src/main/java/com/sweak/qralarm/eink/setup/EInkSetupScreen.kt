package com.sweak.qralarm.eink.setup

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sweak.qralarm.core.designsystem.icon.QRAlarmIcons
import com.sweak.qralarm.core.ui.compose_util.OnResume
import com.sweak.qralarm.eink.shizuku.ShizukuGranter
import com.sweak.qralarm.sync.SyncSetupSection
import com.sweak.qralarm.eink.LocalDeviceHasCamera

@SuppressLint("BatteryLife")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EInkSetupScreen(
    onBackClicked: () -> Unit,
    onOptimizationGuideClicked: () -> Unit
) {
    val viewModel = hiltViewModel<EInkSetupViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val codeSheetBeaconViewModel = hiltViewModel<CodeSheetBeaconViewModel>()
    val context = LocalContext.current

    OnResume { viewModel.refreshStatus() }

    // "Grant everything with Shizuku" may have just granted the Bluetooth permission:
    // (Skips the initial empty list: the beacon card's own OnResume already reads the status.)
    LaunchedEffect(state.shizukuResults) {
        if (state.shizukuResults.isNotEmpty()) codeSheetBeaconViewModel.refreshStatus()
    }

    fun openSettings(action: String, withPackage: Boolean) =
        openSettingsPage(context, action, withPackage)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (com.sweak.qralarm.eink.EInkFork.IS_EINK_DEVICE) "E-ink device setup" else "Device setup", style = MaterialTheme.typography.titleLarge) },
                navigationIcon = {
                    IconButton(onClick = onBackClicked) {
                        Icon(imageVector = QRAlarmIcons.BackArrow, contentDescription = "Back")
                    }
                }
            )
        }
    ) { paddingValues ->
        Column(
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            // ---------------- Camera or not ----------------
            val hasCamera = LocalDeviceHasCamera.current
            SetupCard(title = "This device") {
                Text(
                    if (hasCamera) {
                        "Has a camera: each alarm that requires a code can be stopped with a " +
                                "QR code, the code sheet or either."
                    } else {
                        "No camera: alarms that require a code are stopped with the code " +
                                "sheet, a beacon or wired earbuds."
                    }
                )
                OutlinedButton(
                    onClick = { viewModel.setHasCamera(!hasCamera) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (hasCamera) "This device has no camera" else "This device has a camera")
                }
            }

            // ---------------- Phone <-> Touch sync ----------------
            SyncSetupSection()

            // ---------------- Code sheet ----------------
            CodeSheetCard(viewModel = codeSheetBeaconViewModel)

            // ---------------- Beacon ----------------
            BeaconCard(viewModel = codeSheetBeaconViewModel)

            // ---------------- Headphones ----------------
            SetupCard(title = "3. Headphones (weak, hands-free)") {
                Text(
                    "Keep wired or USB-C earbuds in another room and plug them in to stop the " +
                            "alarm. Bluetooth headphones don't count. If headphones are already " +
                            "plugged in when the alarm starts, this method is off for that alarm."
                )
                Text(
                    "Tick \"Plug in wired earbuds\" on each alarm that should accept it.",
                    fontWeight = FontWeight.Bold
                )
                Text("Headphones plugged in right now: " + if (state.areHeadphonesConnected) "yes" else "no")
            }

            // ---------------- Reliability ----------------
            SetupCard(title = "4. Keep alarms alive overnight") {
                ToggleRow(
                    title = "Alarm guard (persistent notification + 15-min health check)",
                    checked = state.isGuardServiceEnabled,
                    onCheckedChange = viewModel::onGuardServiceToggled
                )
                StatusLine("Unrestricted battery use", state.isIgnoringBatteryOptimizations)
                if (!state.isIgnoringBatteryOptimizations) {
                    OutlinedButton(onClick = {
                        openSettings(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            withPackage = true
                        )
                    }) { Text("Allow unrestricted battery use") }
                }
                OutlinedButton(onClick = onOptimizationGuideClicked) { Text("Open optimization guide") }

                HorizontalDivider()

                Text("Shizuku: " + shizukuStatusText(state.shizukuStatus), fontWeight = FontWeight.Bold)
                Text(
                    state.shizukuDiagnostics,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "With Shizuku running, one tap grants notifications, Bluetooth, full-screen " +
                            "alarms, battery and background exemptions."
                )
                val isShizukuUsable = state.shizukuStatus == ShizukuGranter.Status.Ready ||
                        state.shizukuStatus == ShizukuGranter.Status.PermissionNeeded
                Button(
                    onClick = viewModel::onGrantWithShizuku,
                    enabled = !state.isShizukuBusy && isShizukuUsable,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        when {
                            state.isShizukuBusy -> "Working…"
                            !isShizukuUsable -> "Start Shizuku first (button disabled)"
                            else -> "Grant everything with Shizuku"
                        }
                    )
                }
                OutlinedButton(
                    onClick = viewModel::onDisableAnimationsWithShizuku,
                    enabled = !state.isShizukuBusy && isShizukuUsable,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Turn off system animations (e-ink)") }
                OutlinedButton(
                    onClick = { openSettings(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS, withPackage = false) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("No Shizuku? Open Developer options") }
                Text(
                    "Manual way: in Developer options set Window, Transition and Animator " +
                            "animation scale to \"Animation off\".",
                    style = MaterialTheme.typography.bodySmall
                )
                state.shizukuProgress?.let { progress ->
                    Text(
                        "⏳ $progress",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (state.shizukuResults.isNotEmpty()) {
                    val okCount = state.shizukuResults.count { it.isSuccess }
                    Text(
                        "Result: $okCount of ${state.shizukuResults.size} succeeded",
                        fontWeight = FontWeight.Bold
                    )
                }
                state.shizukuResults.forEach { result ->
                    Text(
                        text = (if (result.isSuccess) "✓ " else "✗ ") + result.command +
                                if (!result.isSuccess && result.output.isNotBlank()) "\n   ${result.output.take(240)}" else "",
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                OutlinedButton(
                    onClick = {
                        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                        clipboard?.setPrimaryClip(
                            android.content.ClipData.newPlainText("QRAlarm Shizuku report", viewModel.shizukuReport())
                        )
                        Toast.makeText(context, "Diagnostics copied", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Copy diagnostics") }
                ToggleRow(
                    title = "Re-apply automatically if something gets revoked",
                    checked = state.isShizukuAutoApplyEnabled,
                    onCheckedChange = viewModel::onShizukuAutoApplyToggled
                )
                Text(
                    "No Shizuku? From a computer: adb shell dumpsys deviceidle whitelist +${context.packageName}",
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            // ---------------- Hisense protection ----------------
            if (state.isHisenseDevice) {
                SetupCard(title = "Hisense protection") {
                    val autorunText = when (state.hisenseAutorunState) {
                        ShizukuGranter.AutorunState.Allowed -> "Auto-run: Allowed ✓"
                        ShizukuGranter.AutorunState.Forbidden -> "Auto-run: Forbidden ✗"
                        ShizukuGranter.AutorunState.Unknown -> "Auto-run: unknown (needs Shizuku)"
                    }
                    Text(
                        autorunText,
                        fontWeight = if (state.hisenseAutorunState == ShizukuGranter.AutorunState.Allowed) {
                            FontWeight.Normal
                        } else {
                            FontWeight.Bold
                        }
                    )
                    OutlinedButton(
                        onClick = {
                            try {
                                context.startActivity(
                                    Intent().setComponent(
                                        ComponentName(HISENSE_AUTORUN_PACKAGE, HISENSE_AUTORUN_ACTIVITY)
                                    )
                                )
                            } catch (_: ActivityNotFoundException) {
                                Toast.makeText(context, "Couldn't open Hisense Auto-run settings", Toast.LENGTH_SHORT).show()
                            } catch (_: SecurityException) {
                                Toast.makeText(context, "Couldn't open Hisense Auto-run settings", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Open Auto-run settings") }
                    Text(
                        "Find QRAlarm in the list and switch it to Allowed. Without this, Hisense " +
                                "won't restart the app after it kills it, and alarms can be missed.",
                        style = MaterialTheme.typography.bodySmall
                    )

                    HorizontalDivider()

                    HisenseWhitelistLine("Freeze whitelist", state.isInHisenseFreezeWhitelist)
                    HisenseWhitelistLine("Memory-clean whitelist", state.isInHisenseMemoryCleanWhitelists)
                    if (state.isInHisenseFreezeWhitelist != true || state.isInHisenseMemoryCleanWhitelists != true) {
                        Text(
                            "\"Grant everything with Shizuku\" above adds QRAlarm to both whitelists.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }
    }

}

/** Opens a system settings page, optionally for this app; a toast if the device has none. */
internal fun openSettingsPage(context: Context, action: String, withPackage: Boolean) {
    try {
        context.startActivity(
            Intent(action).apply {
                if (withPackage) data = "package:${context.packageName}".toUri()
            }
        )
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "Couldn't open that settings page", Toast.LENGTH_SHORT).show()
    }
}

private fun shizukuStatusText(status: ShizukuGranter.Status): String = when (status) {
    ShizukuGranter.Status.NotInstalled -> "not installed"
    ShizukuGranter.Status.NotRunning -> "installed but not running (start it in the Shizuku app)"
    ShizukuGranter.Status.PermissionNeeded -> "running - you'll be asked to allow this app"
    ShizukuGranter.Status.Ready -> "ready"
}

@Composable
internal fun SetupCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    OutlinedCard(
        border = BorderStroke(2.dp, MaterialTheme.colorScheme.onSurface),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(16.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            content()
        }
    }
}

@Composable
private fun ToggleRow(title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
    ) {
        Text(title, modifier = Modifier
            .weight(1f)
            .padding(end = 12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/** "Freeze whitelist ✓" / "✗" / "unknown (needs Shizuku)". [isIn] null = couldn't be read. */
@Composable
private fun HisenseWhitelistLine(label: String, isIn: Boolean?) {
    Text(
        when (isIn) {
            true -> "$label ✓"
            false -> "$label ✗"
            null -> "$label: unknown (needs Shizuku)"
        },
        fontWeight = if (isIn == true) FontWeight.Normal else FontWeight.Bold
    )
}

private const val HISENSE_AUTORUN_PACKAGE = "com.hmct.mobilesafe.tools.autorun"
private const val HISENSE_AUTORUN_ACTIVITY = "com.hmct.mobilesafe.tools.autorun.AutoRunMainActivity"

@Composable
internal fun StatusLine(label: String, ok: Boolean) {
    Text((if (ok) "✓ " else "✗ ") + label, fontWeight = if (ok) FontWeight.Normal else FontWeight.Bold)
}
