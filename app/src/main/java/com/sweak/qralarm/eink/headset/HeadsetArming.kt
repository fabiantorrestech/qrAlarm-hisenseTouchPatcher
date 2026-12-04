package com.sweak.qralarm.eink.headset

/**
 * Decides whether a headset event should stop the alarm. Only a plug-in that happens after the
 * alarm started counts. If wired headphones were already connected when ringing began, the method
 * arms itself once they are all unplugged (otherwise sleeping with earbuds in would defeat it).
 */
class HeadsetArming(initiallyConnectedIds: Set<Int>) {
    var isArmed: Boolean = initiallyConnectedIds.isEmpty()
        private set

    /** Returns true if the newly added wired devices should stop the alarm. */
    fun onDevicesAdded(addedWiredIds: Collection<Int>): Boolean = isArmed && addedWiredIds.isNotEmpty()

    /** Call after devices were removed, with the wired devices still connected. */
    fun onDevicesRemoved(remainingWiredIds: Collection<Int>) {
        if (remainingWiredIds.isEmpty()) isArmed = true
    }
}
