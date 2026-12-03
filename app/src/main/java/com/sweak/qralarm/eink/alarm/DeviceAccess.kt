package com.sweak.qralarm.eink.alarm

import android.app.NotificationManager
import android.content.Context
import android.provider.Settings

/** E-ink fork: small checks for the special-access permissions the Pro-style options use. */
object DeviceAccess {

    fun hasDndAccess(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java)
            ?.isNotificationPolicyAccessGranted == true

    fun canDrawOverlays(context: Context): Boolean = Settings.canDrawOverlays(context)
}
