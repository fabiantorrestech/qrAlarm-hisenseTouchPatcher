package com.sweak.qralarm.eink.alarm

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sweak.qralarm.eink.accessibility.EInkAccessibilityService
import com.sweak.qralarm.eink.settings.EInkSettingsRepository
import com.sweak.qralarm.eink.shizuku.ShizukuGranter
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * E-ink fork: the device facts the alarm editor's e-ink options depend on (a paired beacon, the
 * accessibility service, Do Not Disturb access), plus one-tap fixes through Shizuku.
 */
@HiltViewModel
class EInkAlarmEditorViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    settings: EInkSettingsRepository,
    private val shizukuGranter: ShizukuGranter
) : ViewModel() {

    data class DeviceState(
        val isAccessibilityServiceEnabled: Boolean = false,
        val hasDndAccess: Boolean = false,
        val canDrawOverlays: Boolean = false,
        val isShizukuReady: Boolean = false,
        val fixMessage: String? = null,
        val isFixing: Boolean = false
    )

    val isBeaconPaired: StateFlow<Boolean> = settings.beaconConfig
        .map { it != null }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val hasCodeSheet: StateFlow<Boolean> = settings.codeSheet
        .map { it != null }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Short id of the active code sheet ("92D8"), null when there is none. */
    val codeSheetId: StateFlow<String?> = settings.codeSheet
        .map { it?.shortId }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _deviceState = MutableStateFlow(DeviceState())
    val deviceState = _deviceState.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        _deviceState.update {
            it.copy(
                isAccessibilityServiceEnabled = EInkAccessibilityService.isEnabled(context),
                hasDndAccess = DeviceAccess.hasDndAccess(context),
                canDrawOverlays = DeviceAccess.canDrawOverlays(context),
                isShizukuReady = try {
                    shizukuGranter.status() == ShizukuGranter.Status.Ready ||
                            shizukuGranter.status() == ShizukuGranter.Status.PermissionNeeded
                } catch (_: Throwable) {
                    false
                }
            )
        }
    }

    /** Enables the accessibility service, DND access and "display over other apps" via Shizuku. */
    fun fixWithShizuku() {
        if (_deviceState.value.isFixing) return
        _deviceState.update { it.copy(isFixing = true, fixMessage = "Working…") }
        viewModelScope.launch {
            val message = try {
                if (!shizukuGranter.requestPermission()) {
                    "Shizuku isn't running or this app isn't allowed in it."
                } else {
                    val results = shizukuGranter.runCommands(
                        shizukuGranter.specialFeatureCommands()
                    ) { progress -> _deviceState.update { it.copy(fixMessage = progress) } }
                    val failed = results.filterNot { it.isSuccess }
                    if (failed.isEmpty()) "Done."
                    else "Failed: " + failed.joinToString("; ") { "${it.command} → ${it.output.take(80)}" }
                }
            } catch (throwable: Throwable) {
                "Failed: ${throwable.message}"
            }
            _deviceState.update { it.copy(isFixing = false, fixMessage = message) }
            refresh()
        }
    }
}
