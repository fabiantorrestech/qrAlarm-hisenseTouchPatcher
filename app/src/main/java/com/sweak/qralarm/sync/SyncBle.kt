package com.sweak.qralarm.sync

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.sweak.qralarm.eink.beacon.BeaconScanner
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Direct phone <-> Touch Lite link with no router: the device where an alarm was stopped
 * broadcasts a signed BLE advert for a few minutes; a device whose alarm is ringing scans for it.
 */
@Singleton
class SyncBle @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val beaconScanner: BeaconScanner
) {
    private val bluetoothManager =
        context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var advertiseJob: Job? = null
    private var advertiseCallback: AdvertiseCallback? = null

    fun canAdvert(): Boolean {
        val adapter = bluetoothManager?.adapter ?: return false
        if (!adapter.isEnabled) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_ADVERTISE) !=
            PackageManager.PERMISSION_GRANTED
        ) return false
        return adapter.isMultipleAdvertisementSupported && adapter.bluetoothLeAdvertiser != null
    }

    fun canScan(): Boolean = beaconScanner.isReady()

    /** Broadcasts [packet] for [durationMillis], replacing any advert still running. */
    @SuppressLint("MissingPermission")
    fun advertise(packet: ByteArray, durationMillis: Long) {
        stopAdvertising()
        if (!canAdvert()) return
        val advertiser = bluetoothManager?.adapter?.bluetoothLeAdvertiser ?: return

        val callback = object : AdvertiseCallback() {}
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(false)
            .setTimeout(0)
            .build()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addManufacturerData(BlePacket.MANUFACTURER_ID, packet)
            .build()

        try {
            advertiser.startAdvertising(settings, data, callback)
            advertiseCallback = callback
        } catch (_: Exception) {
            return
        }
        advertiseJob = scope.launch {
            delay(durationMillis)
            stopAdvertising()
        }
    }

    @SuppressLint("MissingPermission")
    fun stopAdvertising() {
        advertiseJob?.cancel()
        advertiseJob = null
        val callback = advertiseCallback ?: return
        advertiseCallback = null
        try {
            bluetoothManager?.adapter?.bluetoothLeAdvertiser?.stopAdvertising(callback)
        } catch (_: Exception) {
        }
    }

    /**
     * Emits the manufacturer data of our sync adverts until cancelled. Uses a hardware filter, so
     * it keeps working with the screen off and costs little.
     */
    @SuppressLint("MissingPermission")
    fun scan(): Flow<ByteArray> = callbackFlow {
        val scanner = bluetoothManager?.adapter?.bluetoothLeScanner
        if (scanner == null || !beaconScanner.hasPermissions()) {
            close(IllegalStateException("Bluetooth LE scanning is unavailable"))
            return@callbackFlow
        }

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                result.scanRecord?.getManufacturerSpecificData(BlePacket.MANUFACTURER_ID)
                    ?.let { trySend(it) }
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { onScanResult(0, it) }
            }

            override fun onScanFailed(errorCode: Int) {
                close(IllegalStateException("BLE scan failed: $errorCode"))
            }
        }

        val filter = ScanFilter.Builder()
            .setManufacturerData(BlePacket.MANUFACTURER_ID, byteArrayOf('Q'.code.toByte()), byteArrayOf(-1))
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setReportDelay(0)
            .build()

        try {
            scanner.startScan(listOf(filter), settings, callback)
        } catch (exception: Exception) {
            close(exception)
            return@callbackFlow
        }

        awaitClose {
            try {
                scanner.stopScan(callback)
            } catch (_: Exception) {
            }
        }
    }
}
