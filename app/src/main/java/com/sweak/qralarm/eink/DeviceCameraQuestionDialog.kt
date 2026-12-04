package com.sweak.qralarm.eink

import androidx.compose.runtime.Composable
import com.sweak.qralarm.core.designsystem.component.QRAlarmDialog

/**
 * First-run question: does this device have a camera to scan QR codes with? The highlighted
 * button is this build's default (no camera on the e-ink build). It can't be dismissed without an
 * answer, and the answer can be changed later in Device setup.
 */
@Composable
fun DeviceCameraQuestionDialog(onAnswered: (hasCamera: Boolean) -> Unit) {
    val cameraText = "Yes"
    val noCameraText = "No"
    val isCameraDefault = EInkFork.USES_CAMERA

    QRAlarmDialog(
        title = "Does this device have a camera?",
        message = "With a camera, each alarm can be stopped by scanning a QR code, typing a " +
                "code from the printed code sheet, or either.\n\n" +
                "Without one (like the Hisense Touch Lite), alarms that need a code are " +
                "stopped with the code sheet, a Bluetooth beacon or wired earbuds.\n\n" +
                "You can change this later in Device setup.",
        onDismissRequest = {},
        onPositiveClick = { onAnswered(isCameraDefault) },
        positiveButtonText = if (isCameraDefault) cameraText else noCameraText,
        onNegativeClick = { onAnswered(!isCameraDefault) },
        negativeButtonText = if (isCameraDefault) noCameraText else cameraText
    )
}
