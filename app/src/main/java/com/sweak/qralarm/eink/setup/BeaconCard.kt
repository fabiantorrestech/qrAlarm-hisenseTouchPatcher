package com.sweak.qralarm.eink.setup

import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sweak.qralarm.core.ui.compose_util.OnResume

/**
 * The BLE beacon: pair (hold flat on the tag, pick it, 5 s calibration), test, forget. Shown on the
 * setup screen and on its own page opened from the alarm editor. Holds its own Bluetooth
 * permission request and re-reads Bluetooth / Location state whenever its screen resumes.
 */
@Composable
fun BeaconCard(
    viewModel: CodeSheetBeaconViewModel,
    title: String = "2. BLE beacon (hands-free)"
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    OnResume { viewModel.refreshStatus() }

    // A scan (pairing, calibration or test) must not keep running once the page is no longer
    // shown: Home pressed (lifecycle below STARTED) or the page left.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) viewModel.onStopPairing()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.onStopPairing()
        }
    }

    val blePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { viewModel.refreshStatus() }

    SetupCard(title = title) {
        Text(
            "Hold this device against a Bluetooth tag kept in another room to stop " +
                    "the alarm. Distance can't be measured reliably, so it only " +
                    "counts when the device is practically touching the tag."
        )
        Text(
            "Pair it here, then tick \"Hold on beacon\" on each alarm that should accept it.",
            fontWeight = FontWeight.Bold
        )

        if (!state.isBleSupported) {
            Text("This device doesn't support Bluetooth LE.", fontWeight = FontWeight.Bold)
        } else {
            StatusLine("Bluetooth permission", state.hasBlePermissions)
            StatusLine("Bluetooth on", state.isBluetoothOn)
            if (!state.isLocationOnIfRequired) StatusLine("Location on (needed for scanning)", false)

            if (!state.hasBlePermissions) {
                OutlinedButton(onClick = {
                    blePermissionLauncher.launch(viewModel.blePermissions())
                }) { Text("Allow Bluetooth access") }
            }
            if (!state.isBluetoothOn) {
                OutlinedButton(onClick = {
                    openSettingsPage(context, Settings.ACTION_BLUETOOTH_SETTINGS, withPackage = false)
                }) { Text("Open Bluetooth settings") }
            }
            if (!state.isLocationOnIfRequired) {
                OutlinedButton(onClick = {
                    openSettingsPage(context, Settings.ACTION_LOCATION_SOURCE_SETTINGS, withPackage = false)
                }) { Text("Open Location settings") }
            }

            state.beaconConfig?.let { config ->
                Text(
                    "Paired: ${config.label}\nTouching ≈ ${config.calibratedMedianRssi} dBm · " +
                            "stops at ≥ ${config.thresholdRssi} dBm",
                    fontWeight = FontWeight.Bold
                )
            }

            when {
                state.calibratingKey != null -> Text(
                    "Calibrating… keep holding it on the tag (${state.calibrationSecondsLeft} s)",
                    fontWeight = FontWeight.Bold
                )

                state.isScanning -> {
                    Text(
                        "Hold this device against your tag, then tap it in the list " +
                                "(strongest signal is on top):"
                    )
                    if (state.nearbyBeacons.isEmpty()) Text("Searching…")
                    state.nearbyBeacons.forEach { beacon ->
                        Text(
                            text = "${beacon.name ?: "(no name)"}  ${beacon.medianRssi} dBm\n" +
                                    beacon.key.take(48),
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { viewModel.onBeaconChosen(beacon) }
                                .padding(vertical = 8.dp)
                        )
                        HorizontalDivider()
                    }
                    OutlinedButton(onClick = viewModel::onStopPairing) { Text("Cancel") }
                }

                state.isTesting -> {
                    Text(
                        text = "Now: ${state.testMedianRssi?.let { "$it dBm" } ?: "no signal"}" +
                                if (state.testIsTouching) "  → WOULD STOP" else "  → would keep ringing",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                    Text("Walk to your bed: it must say \"would keep ringing\" there.")
                    OutlinedButton(onClick = viewModel::onStopPairing) { Text("Stop test") }
                }

                else -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = viewModel::onStartPairing) {
                        Text(if (state.beaconConfig == null) "Pair beacon" else "Re-pair")
                    }
                    if (state.beaconConfig != null) {
                        OutlinedButton(onClick = viewModel::onTestBeacon) { Text("Test") }
                        OutlinedButton(onClick = viewModel::onForgetBeacon) { Text("Forget") }
                    }
                }
            }
        }
        state.beaconMessage?.let { Text(it, fontWeight = FontWeight.Bold) }
    }
}
