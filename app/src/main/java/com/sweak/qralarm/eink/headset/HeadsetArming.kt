package com.sweak.qralarm.eink.headset

/**
 * Decides whether a headset event should stop the alarm. Only a plug-in that happens after the
 * alarm started counts: if wired headphones were already connected when ringing began, the method
 * stays off for that ring (otherwise sleeping with earbuds plugged in would defeat it).
 */
class HeadsetArming(initiallyConnectedIds: Set<Int>) {
    val isArmed: Boolean = initiallyConnectedIds.isEmpty()

    /** Returns true if the newly added wired devices should stop the alarm. */
    fun onDevicesAdded(addedWiredIds: Collection<Int>): Boolean = isArmed && addedWiredIds.isNotEmpty()
}
