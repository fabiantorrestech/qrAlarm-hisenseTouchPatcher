package com.sweak.qralarm.eink

import com.sweak.qralarm.BuildConfig

/**
 * Switches for the Hisense Touch Lite (e-ink, no camera) fork.
 *
 * The device has no camera, so every QR/camera path of upstream QRAlarm is replaced:
 * alarms that require a code are stopped by typing the code of a random cell of a printed
 * code sheet, by holding the device against a paired BLE beacon or by plugging in wired
 * headphones. The upstream emergency task stays available as the last resort.
 */
object EInkFork {
    /**
     * False on the e-ink build: the camera permission is never required and QR UI is hidden.
     * True on the phone build, which works like upstream QRAlarm plus the fork's extras.
     */
    val USES_CAMERA: Boolean = BuildConfig.USES_CAMERA

    /** True on the Hisense Touch Lite build (e-ink theme, no animations). */
    val IS_EINK_DEVICE: Boolean = BuildConfig.IS_EINK_DEVICE

    /** Number of most recently asked cells that are not asked again. */
    const val RECENT_CELLS_TO_AVOID = 10

    /** Wrong attempts after which a new cell is asked. */
    const val WRONG_ATTEMPTS_BEFORE_NEW_CELL = 3
}
