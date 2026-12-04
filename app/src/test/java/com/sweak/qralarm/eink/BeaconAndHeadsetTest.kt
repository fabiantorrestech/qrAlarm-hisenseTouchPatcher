package com.sweak.qralarm.eink

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import com.sweak.qralarm.eink.beacon.BeaconIdentity
import com.sweak.qralarm.eink.beacon.BeaconProximity
import com.sweak.qralarm.eink.beacon.RssiWindow
import com.sweak.qralarm.eink.headset.HeadsetArming
import org.junit.Test

class BeaconAndHeadsetTest {

    @Test
    fun `median ignores a single spike`() {
        assertThat(RssiWindow.median(listOf(-50, -51, -20, -52, -49))).isEqualTo(-50)
        assertThat(RssiWindow.median(listOf(-40, -50))).isEqualTo(-45)
        assertThat(RssiWindow.median(emptyList())).isNull()
    }

    @Test
    fun `window drops samples older than its length`() {
        val window = RssiWindow(windowMillis = 2_500)
        window.add(0, -80)
        window.add(1_000, -45)
        window.add(3_000, -44)
        assertThat(window.size).isEqualTo(2)
    }

    @Test
    fun `touch needs enough samples at or above the threshold`() {
        val threshold = BeaconProximity.thresholdFor(calibratedMedianRssi = -42)
        assertThat(threshold).isEqualTo(-48)

        val window = RssiWindow(BeaconProximity.WINDOW_MILLIS)
        window.add(0, -40)
        window.add(100, -41)
        window.add(200, -43)
        assertThat(BeaconProximity.isTouching(window, threshold)).isFalse() // only 3 samples
        window.add(300, -44)
        assertThat(BeaconProximity.isTouching(window, threshold)).isTrue()

        val farWindow = RssiWindow(BeaconProximity.WINDOW_MILLIS)
        listOf(-70, -65, -30, -72, -68).forEachIndexed { i, rssi -> farWindow.add(i * 100L, rssi) }
        assertThat(BeaconProximity.isTouching(farWindow, threshold)).isFalse() // spike ignored
    }

    @Test
    fun `parses iBeacon and Eddystone identities and falls back to the address`() {
        val iBeacon = byteArrayOf(0x02, 0x15) +
                ByteArray(16) { it.toByte() } +
                byteArrayOf(0x00, 0x01, 0x01, 0x00, -59)
        assertThat(BeaconIdentity.keyFor(iBeacon, null, "aa:bb"))
            .isEqualTo("ibeacon:00010203-0405-0607-0809-0A0B0C0D0E0F:1:256")

        val eddystone = byteArrayOf(0x00, -20) + ByteArray(10) { 0x11 } + ByteArray(6) { 0x22 }
        assertThat(BeaconIdentity.keyFor(null, eddystone, "aa:bb"))
            .isEqualTo("eddystone:11111111111111111111:222222222222")

        assertThat(BeaconIdentity.keyFor(byteArrayOf(0x01), byteArrayOf(0x10), "aa:bb:cc"))
            .isEqualTo("mac:AA:BB:CC")
    }

    @Test
    fun `headphones only count when plugged in after ringing started`() {
        val armed = HeadsetArming(initiallyConnectedIds = emptySet())
        assertThat(armed.onDevicesAdded(listOf(7))).isTrue()
        assertThat(armed.onDevicesAdded(emptyList())).isFalse()

        val alreadyPlugged = HeadsetArming(initiallyConnectedIds = setOf(3))
        assertThat(alreadyPlugged.isArmed).isFalse()
        assertThat(alreadyPlugged.onDevicesAdded(listOf(7))).isFalse()
    }

    @Test
    fun `earbuds plugged in at ring start count after they are unplugged`() {
        val arming = HeadsetArming(initiallyConnectedIds = setOf(3))
        assertThat(arming.onDevicesAdded(listOf(7))).isFalse()

        arming.onDevicesRemoved(remainingWiredIds = setOf(7))
        assertThat(arming.isArmed).isFalse()

        arming.onDevicesRemoved(remainingWiredIds = emptySet())
        assertThat(arming.isArmed).isTrue()
        assertThat(arming.onDevicesAdded(listOf(9))).isTrue()
    }
}
