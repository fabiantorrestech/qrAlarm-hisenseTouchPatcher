package com.sweak.qralarm.eink.disarm

import androidx.compose.runtime.staticCompositionLocalOf
import com.sweak.qralarm.eink.alarm.EInkAlarmOptions
import com.sweak.qralarm.eink.beacon.BeaconConfig
import com.sweak.qralarm.eink.beacon.BeaconProximity
import com.sweak.qralarm.eink.beacon.BeaconScanner
import com.sweak.qralarm.eink.beacon.RssiWindow
import com.sweak.qralarm.eink.headset.HeadsetPlugDetector
import com.sweak.qralarm.eink.settings.EInkSettingsRepository
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import javax.inject.Inject

/** Text shown on the ringing screen listing the hands-free ways to stop the alarm. */
val LocalHandsFreeHint = staticCompositionLocalOf<String?> { null }

/**
 * Stops a ringing alarm without touching the screen: by holding the device against the paired
 * BLE beacon, or by plugging in wired headphones kept in another room.
 */
class HandsFreeDisarm @Inject constructor(
    private val settings: EInkSettingsRepository,
    private val beaconScanner: BeaconScanner,
    private val headsetPlugDetector: HeadsetPlugDetector
) {
    enum class Method { Beacon, Headphones }

    /** The hands-free methods [options] (the ringing alarm's own settings) allow right now. */
    suspend fun availableMethods(options: EInkAlarmOptions): Set<Method> {
        val methods = mutableSetOf<Method>()
        if (options.isBeaconDisarmEnabled &&
            settings.beaconConfig.first() != null &&
            beaconScanner.isReady()
        ) {
            methods += Method.Beacon
        }
        // Earbuds already plugged in when it starts ringing count once they're unplugged:
        if (options.isHeadphoneDisarmEnabled) methods += Method.Headphones
        return methods
    }

    /** Suspends until one of the available methods fires; never returns if none is available. */
    suspend fun awaitDisarm(options: EInkAlarmOptions): Method {
        val methods = availableMethods(options)
        val beaconConfig = settings.beaconConfig.first()

        val flows = buildList {
            if (Method.Beacon in methods && beaconConfig != null) {
                add(beaconTouches(beaconConfig).map { Method.Beacon })
            }
            if (Method.Headphones in methods) {
                add(headsetPlugDetector.plugIns().map { Method.Headphones })
            }
        }

        if (flows.isEmpty()) awaitCancellation()

        return merge(*flows.toTypedArray()).first()
    }

    fun beaconTouches(config: BeaconConfig): Flow<Unit> = flow {
        val window = RssiWindow(BeaconProximity.WINDOW_MILLIS)
        val onlyAddress = if (config.key.startsWith("mac:")) config.address else null

        beaconScanner.scan(onlyAddress = onlyAddress).collect { sample ->
            if (sample.key == config.key) {
                window.add(sample.elapsedMillis, sample.rssi)
                if (BeaconProximity.isTouching(window, config.thresholdRssi)) emit(Unit)
            }
        }
    }.retryWhen { _, attempt ->
        // Bluetooth off, or Android refused the scan (e.g. "scanning too frequently"): try again
        // a little later instead of giving up for the rest of the ring. The code sheet always works.
        delay(if (attempt < 3) 3_000L else 15_000L)
        true
    }

    companion object {
        fun hintFor(methods: Set<Method>): String? {
            if (methods.isEmpty()) return null
            val parts = buildList {
                if (Method.Beacon in methods) add("hold this device on your beacon")
                if (Method.Headphones in methods) add("plug in your earbuds")
            }
            return "Hands-free: " + parts.joinToString(" or ")
        }
    }
}
