package com.sweak.qralarm.eink.headset

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Emits once when wired headphones (3.5 mm, USB-C earbuds or a USB-C-to-3.5 mm adapter) are
 * plugged in after collection started. Bluetooth headphones are ignored: their range would reach
 * the bed.
 */
@Singleton
class HeadsetPlugDetector @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private val audioManager =
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    fun connectedWiredDeviceIds(): Set<Int> =
        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .filter { it.type in WIRED_TYPES }
            .map { it.id }
            .toSet()

    /** Emits Unit for a qualifying plug-in. Earbuds already connected must be unplugged first. */
    fun plugIns(): Flow<Unit> = callbackFlow {
        val arming = HeadsetArming(initiallyConnectedIds = connectedWiredDeviceIds())

        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                val wired = addedDevices.filter { it.isSink && it.type in WIRED_TYPES }.map { it.id }
                if (arming.onDevicesAdded(wired)) trySend(Unit)
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                arming.onDevicesRemoved(connectedWiredDeviceIds())
            }
        }

        // On registration the callback first reports every device already present. If wired
        // headphones were among them the arming is off, and if none were, that first batch holds
        // no wired device - so it can never stop the alarm by itself.
        audioManager.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))

        awaitClose { audioManager.unregisterAudioDeviceCallback(callback) }
    }

    companion object {
        val WIRED_TYPES = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET
        )
    }
}
