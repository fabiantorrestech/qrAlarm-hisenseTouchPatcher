package com.sweak.qralarm.eink.setup

import android.content.Context
import android.net.Uri
import android.os.PowerManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sweak.qralarm.core.domain.alarm.AlarmsRepository
import com.sweak.qralarm.eink.beacon.BeaconConfig
import com.sweak.qralarm.eink.beacon.BeaconProximity
import com.sweak.qralarm.eink.beacon.BeaconScanner
import com.sweak.qralarm.eink.beacon.RssiWindow
import com.sweak.qralarm.eink.codesheet.CodeSheet
import com.sweak.qralarm.eink.codesheet.CodeSheetGenerator
import com.sweak.qralarm.eink.codesheet.CodeSheetRenderer
import com.sweak.qralarm.eink.guard.AlarmGuard
import com.sweak.qralarm.eink.headset.HeadsetPlugDetector
import com.sweak.qralarm.eink.settings.EInkSettingsRepository
import com.sweak.qralarm.eink.shizuku.ShizukuGranter
import rikka.shizuku.Shizuku
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

data class NearbyBeacon(
    val key: String,
    val address: String,
    val name: String?,
    val medianRssi: Int
)

data class EInkSetupState(
    // Code sheet
    val sheetId: String? = null,
    val sheetCreatedText: String? = null,
    val isAlarmActive: Boolean = false,
    val sheetMessage: String? = null,
    val isGenerateConfirmVisible: Boolean = false,
    // Beacon
    val beaconConfig: BeaconConfig? = null,
    val isBleSupported: Boolean = true,
    val hasBlePermissions: Boolean = false,
    val isBluetoothOn: Boolean = false,
    val isLocationOnIfRequired: Boolean = true,
    val isScanning: Boolean = false,
    val nearbyBeacons: List<NearbyBeacon> = emptyList(),
    val calibratingKey: String? = null,
    val calibrationSecondsLeft: Int = 0,
    val isTesting: Boolean = false,
    val testMedianRssi: Int? = null,
    val testIsTouching: Boolean = false,
    val beaconMessage: String? = null,
    // Headphones
    val areHeadphonesConnected: Boolean = false,
    // Reliability
    val isGuardServiceEnabled: Boolean = true,
    val isIgnoringBatteryOptimizations: Boolean = false,
    val shizukuStatus: ShizukuGranter.Status = ShizukuGranter.Status.NotInstalled,
    val isShizukuAutoApplyEnabled: Boolean = true,
    val isShizukuBusy: Boolean = false,
    val shizukuProgress: String? = null,
    val shizukuDiagnostics: String = "",
    val shizukuResults: List<ShizukuGranter.CommandResult> = emptyList(),
    // Hisense protection (shown only on Hisense devices). null = unknown.
    val isHisenseDevice: Boolean = false,
    val hisenseAutorunState: ShizukuGranter.AutorunState = ShizukuGranter.AutorunState.Unknown,
    val isInHisenseFreezeWhitelist: Boolean? = null,
    val isInHisenseMemoryCleanWhitelists: Boolean? = null
)

@HiltViewModel
class EInkSetupViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val settings: EInkSettingsRepository,
    private val alarmsRepository: AlarmsRepository,
    private val beaconScanner: BeaconScanner,
    private val headsetPlugDetector: HeadsetPlugDetector,
    private val shizukuGranter: ShizukuGranter,
    private val alarmGuard: AlarmGuard,
    private val deviceProfile: com.sweak.qralarm.eink.DeviceProfile
) : ViewModel() {

    private val _state = MutableStateFlow(EInkSetupState())
    val state = _state.asStateFlow()

    private var scanJob: Job? = null
    private var hisenseRefreshJob: Job? = null

    // Declared before init {} so they exist when init registers them:
    private val binderReceivedListener = Shizuku.OnBinderReceivedListener { refreshStatus() }
    private val binderDeadListener = Shizuku.OnBinderDeadListener { refreshStatus() }

    private val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    init {
        viewModelScope.launch {
            settings.codeSheet.collect { sheet ->
                _state.update {
                    it.copy(
                        sheetId = sheet?.shortId,
                        sheetCreatedText = sheet?.let { s -> dateFormat.format(Date(s.createdAtMillis)) }
                    )
                }
            }
        }
        viewModelScope.launch {
            alarmsRepository.getAllAlarms().collect { alarms ->
                _state.update {
                    it.copy(isAlarmActive = alarms.any { a -> a.isAlarmRunning || a.snoozeConfig.isAlarmSnoozed })
                }
            }
        }
        viewModelScope.launch {
            settings.beaconConfig.collect { config -> _state.update { it.copy(beaconConfig = config) } }
        }
        viewModelScope.launch {
            settings.isGuardServiceEnabled.collect { e -> _state.update { it.copy(isGuardServiceEnabled = e) } }
        }
        viewModelScope.launch {
            settings.isShizukuAutoApplyEnabled.collect { e -> _state.update { it.copy(isShizukuAutoApplyEnabled = e) } }
        }
        // Shizuku hands its binder over asynchronously; refresh as soon as it arrives or dies:
        try {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
        } catch (_: Throwable) {
        }
        refreshStatus()
    }

    /** Called on resume: permissions, Bluetooth and Shizuku may have changed outside the app. */
    fun refreshStatus() {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        _state.update {
            it.copy(
                isBleSupported = beaconScanner.isSupported(),
                hasBlePermissions = beaconScanner.hasPermissions(),
                isBluetoothOn = beaconScanner.isBluetoothOn(),
                isLocationOnIfRequired = beaconScanner.isLocationOnIfRequired(),
                areHeadphonesConnected = headsetPlugDetector.connectedWiredDeviceIds().isNotEmpty(),
                isIgnoringBatteryOptimizations =
                    powerManager.isIgnoringBatteryOptimizations(context.packageName),
                shizukuStatus = try {
                    shizukuGranter.status()
                } catch (_: Throwable) {
                    ShizukuGranter.Status.NotRunning
                },
                shizukuDiagnostics = shizukuGranter.diagnostics(),
                isHisenseDevice = ShizukuGranter.isHisenseDevice()
            )
        }
        refreshHisenseProtection()
    }

    /** Auto-run and whitelists change outside the app (Hisense's Auto-run screen, its cleaner). */
    private fun refreshHisenseProtection() {
        if (!ShizukuGranter.isHisenseDevice()) return
        // The newest refresh wins, e.g. the one after returning from the Auto-run screen:
        hisenseRefreshJob?.cancel()
        hisenseRefreshJob = viewModelScope.launch {
            val autorunState = try {
                shizukuGranter.hisenseAutorunState()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                ShizukuGranter.AutorunState.Unknown
            }
            val whitelistState = try {
                // Reads settings through the content resolver first: off the main thread.
                withContext(Dispatchers.IO) { shizukuGranter.hisenseWhitelistState() }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                ShizukuGranter.HisenseWhitelistState(null, null)
            }
            // A newer refresh replaced this one: don't overwrite its answer with "unknown".
            ensureActive()
            _state.update {
                it.copy(
                    hisenseAutorunState = autorunState,
                    isInHisenseFreezeWhitelist = whitelistState.isInFreezeWhitelist,
                    isInHisenseMemoryCleanWhitelists = whitelistState.isInMemoryCleanWhitelists
                )
            }
        }
    }

    // ---- Code sheet ----

    fun onGenerateClicked() {
        if (_state.value.isAlarmActive) {
            _state.update { it.copy(sheetMessage = ALARM_ACTIVE_MESSAGE) }
            return
        }
        _state.update { it.copy(isGenerateConfirmVisible = true) }
    }

    fun onGenerateDismissed() {
        _state.update { it.copy(isGenerateConfirmVisible = false) }
    }

    /** Creates and stores a new sheet. The screen then asks where to save the printable PDF. */
    /** The answer to "does this device have a camera?" (first asked at first launch). */
    fun setHasCamera(hasCamera: Boolean) {
        viewModelScope.launch { deviceProfile.setHasCamera(hasCamera) }
    }

    fun onGenerateConfirmed(onGenerated: (sheetId: String) -> Unit) {
        _state.update { it.copy(isGenerateConfirmVisible = false) }
        viewModelScope.launch {
            val sheet = withContext(Dispatchers.Default) {
                CodeSheetGenerator().generate(createdAtMillis = System.currentTimeMillis())
            }
            settings.setCodeSheet(sheet)
            _state.update {
                it.copy(sheetMessage = "New sheet #${sheet.shortId} created. Save the PDF and print it.")
            }
            onGenerated(sheet.shortId)
        }
    }

    fun canExport(): Boolean {
        if (_state.value.isAlarmActive) {
            _state.update { it.copy(sheetMessage = ALARM_ACTIVE_MESSAGE) }
            return false
        }
        if (_state.value.sheetId == null) {
            _state.update { it.copy(sheetMessage = "Generate a sheet first.") }
            return false
        }
        return true
    }

    fun suggestedFileName(extension: String, sheetId: String? = _state.value.sheetId): String =
        "qralarm-code-sheet-${sheetId ?: "new"}.$extension"

    fun blePermissions(): Array<String> = beaconScanner.requiredPermissions

    fun exportPdf(uri: Uri) = export(uri) { sheet, date, out -> CodeSheetRenderer.writePdf(sheet, date, out) }

    fun exportPng(uri: Uri) = export(uri) { sheet, date, out -> CodeSheetRenderer.writePng(sheet, date, out) }

    private fun export(
        uri: Uri,
        write: (CodeSheet, String, java.io.OutputStream) -> Unit
    ) {
        viewModelScope.launch {
            val sheet = settings.codeSheet.first() ?: return@launch
            if (_state.value.isAlarmActive) return@launch
            val message = withContext(Dispatchers.IO) {
                try {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        write(sheet, dateFormat.format(Date(sheet.createdAtMillis)), out)
                    } ?: return@withContext "Couldn't open the file."
                    "Saved. Print at 100% (actual size), cut it out, then delete the file " +
                            "from this device."
                } catch (exception: Exception) {
                    "Couldn't save: ${exception.message}"
                }
            }
            _state.update { it.copy(sheetMessage = message) }
        }
    }

    // ---- Beacon ----

    fun onStartPairing() {
        if (_state.value.isAlarmActive) {
            _state.update { it.copy(beaconMessage = ALARM_ACTIVE_MESSAGE) }
            return
        }
        refreshStatus()
        if (!beaconScanner.isReady()) {
            _state.update { it.copy(beaconMessage = "Allow Bluetooth access and turn Bluetooth" + locationSuffix() + " on first.") }
            return
        }
        stopScanJobs()
        val windows = mutableMapOf<String, Pair<NearbyBeacon, RssiWindow>>()
        _state.update { it.copy(isScanning = true, nearbyBeacons = emptyList(), beaconMessage = null) }

        scanJob = viewModelScope.launch {
            var lastPublish = 0L
            beaconScanner.scan()
                .catch { e -> _state.update { it.copy(beaconMessage = "Scan failed: ${e.message}") } }
                .collect { sample ->
                    val (_, window) = windows.getOrPut(sample.key) {
                        NearbyBeacon(sample.key, sample.address, sample.name, sample.rssi) to RssiWindow(3_000)
                    }
                    window.add(sample.elapsedMillis, sample.rssi)
                    windows[sample.key] = NearbyBeacon(
                        key = sample.key,
                        address = sample.address,
                        name = sample.name ?: windows[sample.key]?.first?.name,
                        medianRssi = window.median() ?: sample.rssi
                    ) to window

                    if (sample.elapsedMillis - lastPublish > 700) {
                        lastPublish = sample.elapsedMillis
                        windows.values.forEach { it.second.prune(sample.elapsedMillis) }
                        val list = windows.values
                            .filter { it.second.size > 0 }
                            .map { it.first }
                            .sortedByDescending { it.medianRssi }
                            .take(8)
                        _state.update { it.copy(nearbyBeacons = list) }
                    }
                }
            _state.update { it.copy(isScanning = false) }
        }
    }

    fun onStopPairing() {
        stopScanJobs()
    }

    /** User is holding the device on this tag: measure it for 5 s and save the threshold. */
    fun onBeaconChosen(beacon: NearbyBeacon) {
        stopScanJobs()
        _state.update {
            it.copy(
                calibratingKey = beacon.key,
                calibrationSecondsLeft = (BeaconProximity.CALIBRATION_MILLIS / 1000).toInt(),
                beaconMessage = "Keep holding the device against the tag…"
            )
        }

        scanJob = viewModelScope.launch {
            val samples = mutableListOf<Int>()
            val countdown = launch {
                var left = (BeaconProximity.CALIBRATION_MILLIS / 1000).toInt()
                while (left > 0) {
                    delay(1_000)
                    left--
                    _state.update { it.copy(calibrationSecondsLeft = left) }
                }
            }
            withTimeoutOrNull(BeaconProximity.CALIBRATION_MILLIS) {
                beaconScanner.scan()
                    .catch { }
                    .collect { sample -> if (sample.key == beacon.key) samples += sample.rssi }
            }
            countdown.cancel()

            val median = RssiWindow.median(samples)
            if (median == null || samples.size < BeaconProximity.MIN_CALIBRATION_SAMPLES) {
                _state.update {
                    it.copy(
                        calibratingKey = null,
                        beaconMessage = "Only ${samples.size} readings from that tag. Hold it " +
                                "closer, check its battery and try again."
                    )
                }
                return@launch
            }

            val config = BeaconConfig(
                key = beacon.key,
                label = beacon.name ?: beacon.key.substringAfter(':').take(18),
                address = beacon.address,
                calibratedMedianRssi = median,
                thresholdRssi = BeaconProximity.thresholdFor(median)
            )
            settings.setBeaconConfig(config)
            _state.update {
                it.copy(
                    calibratingKey = null,
                    nearbyBeacons = emptyList(),
                    beaconMessage = "Paired. Touching reads about $median dBm; the alarm stops " +
                            "at ${config.thresholdRssi} dBm or stronger. Use Test to check it " +
                            "doesn't trigger from your bed."
                )
            }
        }
    }

    fun onTestBeacon() {
        val config = _state.value.beaconConfig ?: return
        if (!beaconScanner.isReady()) {
            _state.update { it.copy(beaconMessage = "Bluetooth isn't ready.") }
            return
        }
        stopScanJobs()
        _state.update { it.copy(isTesting = true, testMedianRssi = null, testIsTouching = false) }
        scanJob = viewModelScope.launch {
            val window = RssiWindow(BeaconProximity.WINDOW_MILLIS)
            val onlyAddress = if (config.key.startsWith("mac:")) config.address else null
            beaconScanner.scan(onlyAddress)
                .catch { e -> _state.update { it.copy(beaconMessage = "Scan failed: ${e.message}") } }
                .collect { sample ->
                    if (sample.key == config.key) {
                        window.add(sample.elapsedMillis, sample.rssi)
                        _state.update {
                            it.copy(
                                testMedianRssi = window.median(),
                                testIsTouching = BeaconProximity.isTouching(window, config.thresholdRssi)
                            )
                        }
                    }
                }
        }
    }

    fun onForgetBeacon() {
        if (_state.value.isAlarmActive) {
            _state.update { it.copy(beaconMessage = ALARM_ACTIVE_MESSAGE) }
            return
        }
        stopScanJobs()
        viewModelScope.launch {
            settings.setBeaconConfig(null)
            _state.update { it.copy(beaconMessage = "Beacon forgotten.") }
        }
    }

    private fun stopScanJobs() {
        scanJob?.cancel()
        scanJob = null
        _state.update {
            it.copy(isScanning = false, isTesting = false, calibratingKey = null, testMedianRssi = null)
        }
    }

    private fun locationSuffix(): String =
        if (beaconScanner.isLocationOnIfRequired()) "" else " and Location"

    // ---- Headphones ----

    // ---- Reliability ----

    fun onGuardServiceToggled(enabled: Boolean) {
        viewModelScope.launch {
            settings.setGuardServiceEnabled(enabled)
            alarmGuard.sync()
        }
    }

    fun onShizukuAutoApplyToggled(enabled: Boolean) {
        viewModelScope.launch { settings.setShizukuAutoApplyEnabled(enabled) }
    }

    fun onGrantWithShizuku() = runShizuku { shizukuGranter.reliabilityCommands() }

    fun onDisableAnimationsWithShizuku() = runShizuku { shizukuGranter.disableSystemAnimationsCommands() }

    private fun runShizuku(commands: () -> List<String>) {
        if (_state.value.isShizukuBusy) return
        _state.update {
            it.copy(isShizukuBusy = true, shizukuResults = emptyList(), shizukuProgress = "Checking Shizuku…")
        }
        viewModelScope.launch {
            val results = try {
                if (shizukuGranter.status() == ShizukuGranter.Status.PermissionNeeded) {
                    _state.update {
                        it.copy(shizukuProgress = "Asking Shizuku for permission… (answer the Shizuku pop-up)")
                    }
                }
                if (shizukuGranter.requestPermission()) {
                    shizukuGranter.runCommands(commands()) { progress ->
                        _state.update { it.copy(shizukuProgress = progress) }
                    }
                } else {
                    listOf(
                        ShizukuGranter.CommandResult(
                            "Shizuku",
                            -1,
                            "Not allowed. ${shizukuGranter.diagnostics()}. Open the Shizuku app, " +
                                    "check it says \"running\", and allow QRAlarm E-Ink under " +
                                    "Authorized applications."
                        )
                    )
                }
            } catch (throwable: Throwable) {
                listOf(
                    ShizukuGranter.CommandResult(
                        "Shizuku",
                        -1,
                        "${throwable.javaClass.simpleName}: ${throwable.message}"
                    )
                )
            }
            _state.update {
                it.copy(isShizukuBusy = false, shizukuProgress = null, shizukuResults = results)
            }
            refreshStatus()
            alarmGuard.sync()
        }
    }

    /** Text for "Copy diagnostics": everything needed to debug a Shizuku failure remotely. */
    fun shizukuReport(): String = buildString {
        appendLine("QRAlarm E-Ink ${com.sweak.qralarm.BuildConfig.VERSION_NAME}")
        appendLine("Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}), ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
        appendLine("Status: ${_state.value.shizukuStatus}")
        appendLine(shizukuGranter.diagnostics())
        _state.value.shizukuResults.forEach { result ->
            appendLine("${if (result.isSuccess) "OK " else "ERR"} [${result.exitCode}] ${result.command}")
            if (result.output.isNotBlank()) appendLine("    ${result.output.take(300)}")
        }
    }

    override fun onCleared() {
        try {
            Shizuku.removeBinderReceivedListener(binderReceivedListener)
            Shizuku.removeBinderDeadListener(binderDeadListener)
        } catch (_: Throwable) {
        }
        scanJob?.cancel()
        super.onCleared()
    }

    companion object {
        private const val ALARM_ACTIVE_MESSAGE =
            "An alarm is ringing or snoozed. Stop it first - no peeking at codes!"
    }
}
