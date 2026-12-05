package com.sweak.qralarm.sync

import android.Manifest
import android.graphics.Bitmap
import android.os.Build
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.sweak.qralarm.BuildConfig
import com.sweak.qralarm.core.ui.compose_util.OnResume
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SyncSetupState(
    val status: SyncCoordinator.Status = SyncCoordinator.Status(),
    val pairingLink: String? = null,
    val isCodeVisible: Boolean = false,
    val canAdvertise: Boolean = false,
    val canScan: Boolean = false,
    val message: String? = null,
    val isBusy: Boolean = false
)

@HiltViewModel
class SyncSetupViewModel @Inject constructor(
    private val coordinator: SyncCoordinator,
    private val ble: SyncBle
) : ViewModel() {

    private val _state = MutableStateFlow(SyncSetupState())
    val state: StateFlow<SyncSetupState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            coordinator.status.collect { status -> _state.update { it.copy(status = status) } }
        }
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            val link = coordinator.currentPairing()?.toUri()
            _state.update {
                it.copy(pairingLink = link, canAdvertise = ble.canAdvert(), canScan = ble.canScan())
            }
        }
    }

    fun createPairing(serverUrl: String) = busy {
        val pairing = coordinator.createPairing(serverUrl.ifBlank { null })
        _state.update {
            it.copy(
                pairingLink = pairing.toUri(),
                isCodeVisible = true,
                message = "Now scan this code with the phone's camera app (or copy it to the phone)."
            )
        }
    }

    fun join(text: String) = busy {
        val result = coordinator.join(text)
        _state.update { it.copy(message = result.message) }
        refresh()
    }

    fun saveServer(url: String) = busy {
        coordinator.setServerUrl(url)
        val error = coordinator.testServer()
        _state.update {
            it.copy(message = if (error == null) "Server reachable ✓" else "Server not reachable: $error")
        }
        refresh()
    }

    fun testServer() = busy {
        val error = coordinator.testServer()
        _state.update {
            it.copy(message = if (error == null) "Server reachable ✓" else "Server not reachable: $error")
        }
    }

    fun syncNow() = busy {
        coordinator.periodicSync()
        _state.update { it.copy(message = "Synced.") }
    }

    fun unpair() = busy {
        coordinator.unpair()
        _state.update { it.copy(pairingLink = null, isCodeVisible = false, message = "Unpaired.") }
    }

    fun setCodeVisible(visible: Boolean) = _state.update { it.copy(isCodeVisible = visible) }

    private fun busy(block: suspend () -> Unit) {
        viewModelScope.launch {
            _state.update { it.copy(isBusy = true, message = null) }
            try {
                block()
            } catch (exception: Exception) {
                _state.update { it.copy(message = exception.message ?: "Something went wrong") }
            } finally {
                _state.update { it.copy(isBusy = false) }
            }
        }
    }
}

/** "Sync with your other device" card, shown at the top of the device setup screen. */
@Composable
fun SyncSetupSection() {
    val viewModel = hiltViewModel<SyncSetupViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current
    var serverField by rememberSaveable(state.status.serverUrl) {
        mutableStateOf(state.status.serverUrl ?: "")
    }
    var joinField by rememberSaveable { mutableStateOf("") }

    OnResume { viewModel.refresh() }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { viewModel.refresh() }

    OutlinedCard(
        border = BorderStroke(2.dp, MaterialTheme.colorScheme.onSurface),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(16.dp)
        ) {
            Text("Sync with your other device", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                "Stop or snooze an alarm on the phone and it stops on the Touch too, and the other " +
                        "way round. With a home server, alarm times and settings also stay the same on " +
                        "both; without one, give the alarm the same time on both devices. How each " +
                        "device stops an alarm (QR, code sheet, beacon…) is set on that device. " +
                        "Uses your home server when it's reachable and Bluetooth when it isn't. " +
                        "If sync fails, both alarms simply ring."
            )

            val status = state.status
            if (!status.isPaired) {
                if (status.isPairingKindMismatch) {
                    Text(
                        if (BuildConfig.DEBUG) {
                            "✗ The saved pairing is from a release build, so this test build ignores it."
                        } else {
                            "✗ The saved pairing is from a test build, so this app ignores it."
                        },
                        fontWeight = FontWeight.Bold
                    )
                    TextButton(onClick = viewModel::unpair, enabled = !state.isBusy) { Text("Unpair") }
                }
                Text("Not paired.", fontWeight = FontWeight.Bold)
                Text("On ONE device (the Touch Lite is easiest): enter the server address if you have one, then tap Create pairing code. On the other device: scan it with the camera app, or paste it below.")
                OutlinedTextField(
                    value = serverField,
                    onValueChange = { serverField = it },
                    label = { Text("Home server (optional), e.g. http://192.168.1.20:8787") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = { viewModel.createPairing(serverField) },
                    enabled = !state.isBusy,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Create pairing code") }
                OutlinedTextField(
                    value = joinField,
                    onValueChange = { joinField = it },
                    label = { Text("Or paste a pairing code (qralarmsync://…)") },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    onClick = { viewModel.join(joinField) },
                    enabled = !state.isBusy && joinField.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Join with pasted code") }
            } else {
                Text(
                    "✓ Paired · group ${status.groupId?.take(6)}" +
                            if (status.serverUrl != null) " · ${status.linkedAlarms} alarms linked" else "",
                    fontWeight = FontWeight.Bold
                )
                Text(
                    when {
                        status.serverUrl == null -> "No home server: alarms set to the same minute on both devices are linked; only stop and snooze are shared, not settings."
                        status.lastServerError != null -> "✗ Server ${status.serverUrl}: ${status.lastServerError}"
                        status.lastServerContactAt != null -> "✓ Server ${status.serverUrl}, last contact " +
                                DateUtils.getRelativeTimeSpanString(status.lastServerContactAt)
                        else -> "Server ${status.serverUrl}: not contacted yet"
                    }
                )
                Text((if (state.canScan) "✓" else "✗") + " Bluetooth listening (needs Bluetooth + location on)")
                Text(
                    (if (state.canAdvertise) "✓" else "✗") + " Bluetooth sending" +
                            if (state.canAdvertise) "" else " (not supported here, or not allowed)"
                )
                status.lastRemoteEventAt?.let {
                    Text("Last message from the other device: " + DateUtils.getRelativeTimeSpanString(it))
                }

                if (!state.canAdvertise || !state.canScan) {
                    OutlinedButton(
                        onClick = {
                            permissionLauncher.launch(
                                buildList {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                        add(Manifest.permission.BLUETOOTH_SCAN)
                                        add(Manifest.permission.BLUETOOTH_ADVERTISE)
                                    }
                                    add(Manifest.permission.ACCESS_FINE_LOCATION)
                                    add(Manifest.permission.ACCESS_COARSE_LOCATION)
                                }.toTypedArray()
                            )
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Allow Bluetooth for sync") }
                }

                OutlinedTextField(
                    value = serverField,
                    onValueChange = { serverField = it },
                    label = { Text("Home server, e.g. http://192.168.1.20:8787") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { viewModel.saveServer(serverField) }, enabled = !state.isBusy) {
                        Text("Save & test")
                    }
                    OutlinedButton(onClick = viewModel::syncNow, enabled = !state.isBusy) {
                        Text("Sync now")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { viewModel.setCodeVisible(!state.isCodeVisible) }) {
                        Text(if (state.isCodeVisible) "Hide pairing code" else "Show pairing code")
                    }
                    TextButton(onClick = viewModel::unpair, enabled = !state.isBusy) { Text("Unpair") }
                }
            }

            val link = state.pairingLink
            if (state.isCodeVisible && link != null) {
                val qr = remember(link) { qrBitmap(link) }
                if (qr != null) {
                    Image(
                        bitmap = qr,
                        contentDescription = "Pairing QR code",
                        filterQuality = FilterQuality.None,
                        modifier = Modifier.size(260.dp)
                    )
                }
                Text("Keep this code private: anyone with it can stop your alarms.", fontWeight = FontWeight.Bold)
                OutlinedButton(onClick = { clipboard.setText(AnnotatedString(link)) }) {
                    Text("Copy pairing code")
                }
            }

            state.message?.let { Text(it, fontWeight = FontWeight.Bold) }
        }
    }
}

private fun qrBitmap(text: String, size: Int = 512): ImageBitmap? = try {
    val matrix = QRCodeWriter().encode(
        text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 2)
    )
    val pixels = IntArray(size * size) { index ->
        if (matrix[index % size, index / size]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
    }
    Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888).asImageBitmap()
} catch (_: Exception) {
    null
}
