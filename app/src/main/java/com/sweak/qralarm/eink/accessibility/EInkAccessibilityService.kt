package com.sweak.qralarm.eink.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import com.sweak.qralarm.alarm.activity.AlarmActivity
import com.sweak.qralarm.eink.ringing.EInkRingingGuard
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * E-ink fork: "QRAlarm E-Ink guard". Does nothing unless an alarm is ringing. Then, per that
 * alarm's options:
 * - Power-off guard: closes the power menu as soon as it opens.
 * - Do not leave alarm: brings the alarm screen back when another app comes to the front.
 * Accessibility services may start activities from the background, which plain apps can't.
 */
@AndroidEntryPoint
class EInkAccessibilityService : AccessibilityService() {

    @Inject
    lateinit var ringingGuard: EInkRingingGuard

    private var lastBringBackAt = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val ringing = ringingGuard.ringingAlarm.value ?: return
        val eventPackage = event.packageName?.toString() ?: return
        if (eventPackage == packageName) return

        if (ringing.options.isPowerOffGuardEnabled && isPowerMenu(event, eventPackage)) {
            closePowerMenu()
            bringAlarmBack(ringing.alarmId)
            return
        }

        // The notification shade, lock screen and keyboard are System UI; leaving them alone keeps
        // the alarm's own unlock prompts working.
        if (ringing.options.isDoNotLeaveEnabled && eventPackage !in IGNORED_PACKAGES) {
            bringAlarmBack(ringing.alarmId)
        }
    }

    override fun onInterrupt() = Unit

    private fun isPowerMenu(event: AccessibilityEvent, eventPackage: String): Boolean {
        if (eventPackage != "android" && eventPackage != SYSTEM_UI_PACKAGE &&
            !eventPackage.contains("hisense", ignoreCase = true)
        ) return false

        val className = event.className?.toString().orEmpty()
        if (className.contains("GlobalActions", ignoreCase = true) ||
            className.contains("PowerMenu", ignoreCase = true) ||
            className.contains("ShutDown", ignoreCase = true)
        ) return true

        val eventText = event.text.joinToString(" ") + " " + (event.contentDescription ?: "")
        if (POWER_MENU_WORDS.any { eventText.contains(it, ignoreCase = true) }) return true

        // Some menus only expose their buttons in the window's view tree:
        return try {
            val root = rootInActiveWindow ?: return false
            POWER_MENU_WORDS.any { word -> root.findAccessibilityNodeInfosByText(word).isNotEmpty() }
        } catch (_: Exception) {
            false
        }
    }

    private fun closePowerMenu() {
        performGlobalAction(GLOBAL_ACTION_BACK)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            try {
                @Suppress("DEPRECATION")
                sendBroadcast(Intent(Intent.ACTION_CLOSE_SYSTEM_DIALOGS))
            } catch (_: Exception) {
            }
        }
    }

    private fun bringAlarmBack(alarmId: Long) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastBringBackAt < BRING_BACK_DEBOUNCE_MILLIS) return
        lastBringBackAt = now
        try {
            startActivity(
                Intent(this, AlarmActivity::class.java).apply {
                    putExtra(AlarmActivity.EXTRA_ALARM_ID, alarmId)
                    putExtra(AlarmActivity.EXTRA_LAUNCHED_FROM_MAIN_ACTIVITY, false)
                    putExtra(AlarmActivity.EXTRA_IS_RELAUNCH, true)
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    )
                }
            )
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
        private const val BRING_BACK_DEBOUNCE_MILLIS = 1_500L
        private val IGNORED_PACKAGES = setOf(SYSTEM_UI_PACKAGE, "android")
        private val POWER_MENU_WORDS = listOf(
            "Power off", "Shut down", "Restart", "Reboot", "关机", "重启", "重新启动"
        )

        fun componentName(context: Context) =
            ComponentName(context, EInkAccessibilityService::class.java)

        fun isEnabled(context: Context): Boolean {
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val ours = componentName(context)
            return enabled.split(':').any {
                ComponentName.unflattenFromString(it) == ours
            }
        }
    }
}
