package com.sweak.qralarm.eink.setup

import android.content.Context
import android.os.PowerManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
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
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** The code sheet and beacon cards have their own state: [CodeSheetBeaconViewModel]. */
data class EInkSetupState(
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
    private val headsetPlugDetector: HeadsetPlugDetector,
    private val shizukuGranter: ShizukuGranter,
    private val alarmGuard: AlarmGuard,
    private val deviceProfile: com.sweak.qralarm.eink.DeviceProfile
) : ViewModel() {

    private val _state = MutableStateFlow(EInkSetupState())
    val state = _state.asStateFlow()

    private var hisenseRefreshJob: Job? = null

    // Declared before init {} so they exist when init registers them:
    private val binderReceivedListener = Shizuku.OnBinderReceivedListener { refreshStatus() }
    private val binderDeadListener = Shizuku.OnBinderDeadListener { refreshStatus() }

    init {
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

    /** Called on resume: permissions and Shizuku may have changed outside the app. */
    fun refreshStatus() {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        _state.update {
            it.copy(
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

    /** The answer to "does this device have a camera?" (first asked at first launch). */
    fun setHasCamera(hasCamera: Boolean) {
        viewModelScope.launch { deviceProfile.setHasCamera(hasCamera) }
    }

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
                                    "check it says \"running\", and allow " +
                                    "${context.getString(com.sweak.qralarm.R.string.app_name)} under " +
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
        appendLine("${context.getString(com.sweak.qralarm.R.string.app_name)} ${com.sweak.qralarm.BuildConfig.VERSION_NAME}")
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
        super.onCleared()
    }
}
