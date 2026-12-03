package com.sweak.qralarm.eink.beacon

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.ParcelUuid
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class BeaconScanner @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    data class Sample(
        val key: String,
        val address: String,
        val name: String?,
        val rssi: Int,
        val elapsedMillis: Long
    )

    class ScanFailedException(val errorCode: Int) : Exception("BLE scan failed: $errorCode")

    private val bluetoothManager: BluetoothManager? =
        context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager

    val requiredPermissions: Array<String>
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Location too: without it Android hides iBeacon/Eddystone adverts from scans.
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        } else {
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        }

    fun isSupported(): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) &&
                bluetoothManager?.adapter != null

    fun hasPermissions(): Boolean = requiredPermissions.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    fun isBluetoothOn(): Boolean = bluetoothManager?.adapter?.isEnabled == true

    /** Before Android 12, BLE scan results are only delivered while location services are on. */
    fun isLocationOnIfRequired(): Boolean {
        val locationManager =
            context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return false
        return LocationManagerCompat.isLocationEnabled(locationManager)
    }

    fun isReady(): Boolean =
        isSupported() && hasPermissions() && isBluetoothOn() && isLocationOnIfRequired()

    /**
     * Scans with low latency until the collector cancels. When [onlyAddress] is set, a hardware
     * filter is used, which also keeps the scan running while the screen is off.
     */
    @SuppressLint("MissingPermission")
    fun scan(onlyAddress: String? = null): Flow<Sample> = callbackFlow {
        val scanner = bluetoothManager?.adapter?.bluetoothLeScanner
        if (scanner == null || !hasPermissions()) {
            close(IllegalStateException("Bluetooth LE scanning is unavailable"))
            return@callbackFlow
        }

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                trySend(result.toSample())
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { trySend(it.toSample()) }
            }

            override fun onScanFailed(errorCode: Int) {
                close(ScanFailedException(errorCode))
            }
        }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setReportDelay(0)
            .build()
        val filters = if (onlyAddress != null) {
            listOf(ScanFilter.Builder().setDeviceAddress(onlyAddress).build())
        } else {
            emptyList()
        }

        try {
            scanner.startScan(filters, settings, callback)
        } catch (exception: Exception) {
            close(exception)
            return@callbackFlow
        }

        awaitClose {
            try {
                scanner.stopScan(callback)
            } catch (_: Exception) { /* Bluetooth turned off meanwhile */
            }
        }
    }

    private fun ScanResult.toSample(): Sample {
        val record = scanRecord
        return Sample(
            key = BeaconIdentity.keyFor(
                appleManufacturerData =
                    record?.getManufacturerSpecificData(BeaconIdentity.APPLE_COMPANY_ID),
                eddystoneServiceData = record?.getServiceData(EDDYSTONE_UUID),
                address = device.address
            ),
            address = device.address,
            name = record?.deviceName,
            rssi = rssi,
            elapsedMillis = SystemClock.elapsedRealtime()
        )
    }

    companion object {
        private val EDDYSTONE_UUID: ParcelUuid =
            ParcelUuid.fromString("0000FEAA-0000-1000-8000-00805F9B34FB")
    }
}
