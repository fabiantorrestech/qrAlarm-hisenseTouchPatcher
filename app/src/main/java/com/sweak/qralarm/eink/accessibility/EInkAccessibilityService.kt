package com.sweak.qralarm.eink.accessibility

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import com.sweak.qralarm.alarm.activity.AlarmActivity
import com.sweak.qralarm.eink.diag.AlarmEventLog
import com.sweak.qralarm.eink.ringing.EInkRingingGuard
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * E-ink fork: "QRAlarm E-Ink guard". Does nothing unless an alarm is ringing. Then, per that
 * alarm's options:
 * - Power-off guard: closes the power menu as soon as it opens.
 * - Do not leave alarm: brings the alarm screen back when another app comes to the front.
 * Accessibility services may start activities from the background, which plain apps can't.
 *
 * Both run as one short sequence on the main thread ([runGuardStep]):
 * 1. Power menu only: close it with ACTION_CLOSE_SYSTEM_DIALOGS (Android 11 and lower), which
 *    can't reach the alarm screen. Global Back is used only on Android 12+ (that broadcast is
 *    blocked there) or when the menu is still open on a re-check: Back goes to the focused window,
 *    and the Hisense power menu doesn't take focus, so Back lands on the alarm screen.
 * 2. Once the menu is gone, check the alarm screen is in front; if not, start it and re-check a
 *    few times. A burst of window events joins the running sequence instead of being dropped, so
 *    the alarm can't be left hidden by a debounce.
 */
@AndroidEntryPoint
class EInkAccessibilityService : AccessibilityService() {

    @Inject
    lateinit var ringingGuard: EInkRingingGuard

    private val handler = Handler(Looper.getMainLooper())
    private val guardStep = Runnable { runGuardStep() }
    private val alarmScreenTracker = AlarmScreenTracker()

    /** The running close-and-bring-back sequence, or null. Main thread only. */
    private var sequence: GuardSequence? = null

    private class GuardSequence(val alarmId: Long) {
        var reason: String = REASON_LEFT_APP
        var isPowerMenuOpen = false
        var powerMenuClosedVia = ""
        var powerMenuRetriesLeft = 0
        var bringBackAttemptsLeft = MAX_BRING_BACK_ATTEMPTS
        var bringBackAttemptsMade = 0
    }

    override fun onCreate() {
        super.onCreate()
        application.registerActivityLifecycleCallbacks(alarmScreenTracker)
    }

    override fun onDestroy() {
        handler.removeCallbacks(guardStep)
        sequence = null
        application.unregisterActivityLifecycleCallbacks(alarmScreenTracker)
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val ringing = ringingGuard.ringingAlarm.value ?: return
        val eventPackage = event.packageName?.toString() ?: return
        if (eventPackage == packageName) return

        if (ringing.options.isPowerOffGuardEnabled && isPowerMenu(event, eventPackage)) {
            onPowerMenuOpened(ringing.alarmId)
            return
        }

        // The notification shade, lock screen and keyboard are System UI; leaving them alone keeps
        // the alarm's own unlock prompts working.
        if (ringing.options.isDoNotLeaveEnabled && eventPackage !in IGNORED_PACKAGES) {
            onOtherAppInFront(ringing.alarmId)
        }
    }

    override fun onInterrupt() = Unit

    private fun onPowerMenuOpened(alarmId: Long) {
        val current = sequence?.takeIf { it.alarmId == alarmId } ?: GuardSequence(alarmId)
        current.reason = REASON_POWER_MENU
        current.isPowerMenuOpen = true
        current.powerMenuClosedVia = closePowerMenuFirstTry()
        current.powerMenuRetriesLeft = MAX_POWER_MENU_RETRIES
        current.bringBackAttemptsLeft = MAX_BRING_BACK_ATTEMPTS
        sequence = current
        // Re-check only after the menu had time to go, so bringing the alarm back can't race it:
        handler.removeCallbacks(guardStep)
        handler.postDelayed(guardStep, POWER_MENU_RECHECK_MILLIS)
    }

    private fun onOtherAppInFront(alarmId: Long) {
        val current = sequence
        if (current != null && current.alarmId == alarmId) {
            // A sequence is already running: give it its attempts back; its timer keeps going.
            current.bringBackAttemptsLeft = MAX_BRING_BACK_ATTEMPTS
            return
        }
        sequence = GuardSequence(alarmId)
        handler.removeCallbacks(guardStep)
        // A moment for the alarm screen's own pause to be seen before checking what's in front:
        handler.postDelayed(guardStep, LEFT_APP_CHECK_DELAY_MILLIS)
    }

    /** Returns how it tried to close the menu, for the log. */
    private fun closePowerMenuFirstTry(): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && sendCloseSystemDialogs()) {
            return "close_system_dialogs"
        }
        performGlobalAction(GLOBAL_ACTION_BACK)
        return "back"
    }

    private fun sendCloseSystemDialogs(): Boolean = try {
        @Suppress("DEPRECATION")
        sendBroadcast(Intent(Intent.ACTION_CLOSE_SYSTEM_DIALOGS))
        true
    } catch (_: Exception) {
        false
    }

    private fun runGuardStep() {
        val current = sequence ?: return
        val ringing = ringingGuard.ringingAlarm.value
        if (ringing == null || ringing.alarmId != current.alarmId) {
            sequence = null
            return
        }

        if (current.isPowerMenuOpen) {
            val isShowing = isPowerMenuShowing()
            // Unknown (no window list): one Back is tried, then it counts as closed.
            val needsRetry = isShowing == true ||
                    (isShowing == null && current.powerMenuClosedVia != "back")
            if (needsRetry && current.powerMenuRetriesLeft > 0) {
                current.powerMenuRetriesLeft--
                // The alarm screen ignores Back while ringing, so this can't send it away:
                performGlobalAction(GLOBAL_ACTION_BACK)
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) sendCloseSystemDialogs()
                current.powerMenuClosedVia = "back"
                handler.postDelayed(guardStep, POWER_MENU_RECHECK_MILLIS)
                return
            }
            current.isPowerMenuOpen = false
            AlarmEventLog.log(this, "POWER_MENU_CLOSED") {
                "alarmId=${current.alarmId} via=${current.powerMenuClosedVia} " +
                        "stillShowing=$isShowing"
            }
        }

        if (alarmScreenTracker.isAlarmScreenResumed) {
            sequence = null
            return
        }
        if (current.bringBackAttemptsLeft <= 0) {
            AlarmEventLog.log(this, "ALARM_BRING_BACK_GAVE_UP") {
                "alarmId=${current.alarmId} reason=${current.reason} " +
                        "attempts=${current.bringBackAttemptsMade}"
            }
            sequence = null
            return
        }

        current.bringBackAttemptsLeft--
        current.bringBackAttemptsMade++
        val error = startAlarmScreen(current.alarmId)
        AlarmEventLog.log(this, "ALARM_BROUGHT_BACK") {
            "alarmId=${current.alarmId} reason=${current.reason} " +
                    "attempt=${current.bringBackAttemptsMade}" +
                    (error?.let { " error=$it" } ?: "")
        }
        handler.postDelayed(guardStep, BRING_BACK_RECHECK_MILLIS)
    }

    /** Null when started, else the error. */
    private fun startAlarmScreen(alarmId: Long): String? = try {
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
        null
    } catch (exception: Exception) {
        exception.toString()
    }

    private fun isPowerMenu(event: AccessibilityEvent, eventPackage: String): Boolean {
        if (!isPowerMenuPackage(eventPackage)) return false

        if (hasPowerMenuClassName(event.className)) return true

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

    /**
     * Whether a power menu window is still on screen; null if the window list isn't available.
     * The Hisense menu doesn't take focus, so all windows are checked, not just the active one.
     */
    private fun isPowerMenuShowing(): Boolean? {
        val allWindows = try {
            windows
        } catch (_: Exception) {
            return null
        }
        if (allWindows.isNullOrEmpty()) return null
        return allWindows.any { window -> looksLikePowerMenu(window) }
    }

    private fun looksLikePowerMenu(window: AccessibilityWindowInfo): Boolean = try {
        val isSystemWindow = window.type == AccessibilityWindowInfo.TYPE_SYSTEM
        val root = window.root
        val rootPackage = root?.packageName?.toString().orEmpty()
        when {
            isSystemWindow && hasPowerMenuClassName(window.title) -> true
            root == null || !isPowerMenuPackage(rootPackage) -> false
            hasPowerMenuClassName(root.className) -> true
            else -> POWER_MENU_WORDS.any { word ->
                root.findAccessibilityNodeInfosByText(word).isNotEmpty()
            }
        }
    } catch (_: Exception) {
        false
    }

    private fun isPowerMenuPackage(eventPackage: String): Boolean =
        eventPackage == "android" || eventPackage == SYSTEM_UI_PACKAGE ||
                eventPackage.contains("hisense", ignoreCase = true)

    private fun hasPowerMenuClassName(name: CharSequence?): Boolean {
        val text = name?.toString() ?: return false
        return POWER_MENU_CLASS_HINTS.any { text.contains(it, ignoreCase = true) }
    }

    /** Whether an alarm screen of this app is resumed (in front, not covered by another app). */
    private class AlarmScreenTracker : Application.ActivityLifecycleCallbacks {
        var isAlarmScreenResumed = false
            private set

        override fun onActivityResumed(activity: Activity) {
            if (activity is AlarmActivity) isAlarmScreenResumed = true
        }

        override fun onActivityPaused(activity: Activity) {
            if (activity is AlarmActivity) isAlarmScreenResumed = false
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    companion object {
        private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
        private const val REASON_POWER_MENU = "power_menu"
        private const val REASON_LEFT_APP = "left_app"

        /** Time for the power menu to close before it is checked again. */
        private const val POWER_MENU_RECHECK_MILLIS = 300L
        private const val MAX_POWER_MENU_RETRIES = 2
        private const val LEFT_APP_CHECK_DELAY_MILLIS = 200L
        /** Bring-back attempts per sequence, BRING_BACK_RECHECK_MILLIS apart (about 2 s). */
        private const val MAX_BRING_BACK_ATTEMPTS = 3
        private const val BRING_BACK_RECHECK_MILLIS = 700L

        private val IGNORED_PACKAGES = setOf(SYSTEM_UI_PACKAGE, "android")
        private val POWER_MENU_CLASS_HINTS = listOf("GlobalActions", "PowerMenu", "ShutDown")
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
