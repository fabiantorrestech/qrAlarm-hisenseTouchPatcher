package com.sweak.qralarm.eink.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.sweak.qralarm.alarm.activity.AlarmActivity
import com.sweak.qralarm.eink.EInkFork
import com.sweak.qralarm.eink.diag.AlarmEventLog
import com.sweak.qralarm.eink.ringing.EInkRingingGuard
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * E-ink fork: "QRAlarm E-Ink guard". Does nothing unless an alarm is ringing. Then, per that
 * alarm's options:
 * - Power-off guard: closes the power menu as soon as it opens.
 * - Do not leave alarm: brings the alarm screen back when another app comes to the front.
 * - Ring start (every alarm on the e-ink build, Do not leave alarms on the phone build): with the
 *   screen on, Android shows only a heads-up notification instead of the alarm screen; if the
 *   alarm screen isn't in front [RING_START_CHECK_DELAY_MILLIS] after the ring started, it's
 *   brought forward ([onRingStarted]).
 * Accessibility services may start activities from the background, which plain apps can't.
 *
 * Both run as one short sequence on the main thread:
 * 1. Power menu only, two ways to close it:
 *    - Focusless menu (Hisense `GlobalActionsEpdVerticalView`, a system_server float window that
 *      never takes key focus, so Back reaches the alarm screen instead): one gesture tap on an
 *      empty spot of the menu, which its own touch listener treats as "dismiss". Tapped only on
 *      positive evidence that the menu is showing ([tryTapPowerMenu]); one retry if the menu sends
 *      another window event.
 *    - Any other menu (stock System UI dialogs take focus): global Back, re-sent up to
 *      [MAX_BACK_RETRIES] times while the menu's node still exists. The alarm screen ignores Back
 *      while ringing, so a Back that misses the menu is harmless.
 *    Never send ACTION_CLOSE_SYSTEM_DIALOGS here: on the Hisense Touch it crashed system_server
 *    (soft reboot, 2026-12-04): "Error receiving broadcast Intent { act=CLOSE_SYSTEM_DIALOGS } in
 *    GlobalActionsEpdVerticalView$3 ... IllegalArgumentException: View=GlobalActionsEpdVerticalView
 *    not attached to window manager". A dismissed power menu leaves that receiver behind.
 * 2. Then check the alarm screen is in front; if not (and no phone call is active), start it and
 *    re-check a few times. During a call it waits for the call to end. A burst of window events
 *    joins the running sequence instead of being dropped, so the alarm can't be left hidden by a
 *    debounce.
 */
@AndroidEntryPoint
class EInkAccessibilityService : AccessibilityService() {

    @Inject
    lateinit var ringingGuard: EInkRingingGuard

    private val handler = Handler(Looper.getMainLooper())
    private val guardStep = Runnable { runGuardStep() }
    private val powerMenuTap = Runnable { tryTapPowerMenu() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var ringStartsJob: Job? = null

    /** The running close-and-bring-back sequence, or null. Main thread only. */
    private var sequence: GuardSequence? = null

    /**
     * When the last power menu window event arrived (elapsedRealtime), or 0 once any other window
     * event came after it. The evidence a tap needs.
     */
    private var powerMenuSeenAt = 0L

    private class GuardSequence(val alarmId: Long) {
        var reason: String = REASON_LEFT_APP
        var isPowerMenuOpen = false
        var closesByTap = false
        /** The menu's node from its window event, to see whether it's gone; null if unavailable. */
        var menuNode: AccessibilityNodeInfo? = null
        var isTapPending = false
        var tapsSent = 0
        var backsSent = 0
        var backRetriesLeft = 0
        var bringBackAttemptsLeft = MAX_BRING_BACK_ATTEMPTS
        var bringBackAttemptsMade = 0
        /** ALARM_BRING_BACK_SKIPPED reason=in_call was logged for this sequence. */
        var isInCallSkipLogged = false
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        ringStartsJob?.cancel()
        ringStartsJob = scope.launch {
            ringingGuard.ringStarts.collect { ringing -> onRingStarted(ringing) }
        }
        // ringStarts has no replay: a ring that began before the service connected (e.g. the
        // alarm restarted a killed process) gets the same check now. Not when the alarm screen is
        // already in front: accessibility services re-bind mid-ring (seen every few seconds on the
        // Touch), and nothing needs bringing back then.
        val ringing = ringingGuard.ringingAlarm.value
        if (ringing != null && !AlarmScreenPresence.isAlarmScreenResumed) onRingStarted(ringing)
    }

    override fun onDestroy() {
        scope.cancel()
        handler.removeCallbacks(guardStep)
        handler.removeCallbacks(powerMenuTap)
        sequence = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val ringing = ringingGuard.ringingAlarm.value
        val eventPackage = event.packageName?.toString()
        if (ringing == null || eventPackage == null || eventPackage == packageName) {
            powerMenuSeenAt = 0L
            return
        }

        if (ringing.options.isPowerOffGuardEnabled && isPowerMenu(event, eventPackage)) {
            powerMenuSeenAt = SystemClock.elapsedRealtime()
            onPowerMenuOpened(ringing.alarmId, event, eventPackage)
            return
        }
        powerMenuSeenAt = 0L

        // The notification shade, lock screen and keyboard are System UI; leaving them alone keeps
        // the alarm's own unlock prompts working.
        if (ringing.options.isDoNotLeaveEnabled && eventPackage !in IGNORED_PACKAGES) {
            onOtherAppInFront(ringing.alarmId)
        }
    }

    override fun onInterrupt() = Unit

    /**
     * A ring started (first ring, snooze or chain re-ring). With the screen off the full-screen
     * notification shows the alarm screen; with it on Android may show only a heads-up, and no
     * window event follows to trigger Do not leave. So the bring-back check runs once after
     * [RING_START_CHECK_DELAY_MILLIS], with the usual attempt cap; it stops as soon as the alarm
     * stops ringing.
     */
    private fun onRingStarted(ringing: EInkRingingGuard.RingingAlarm) {
        if (!EInkFork.IS_EINK_DEVICE && !ringing.options.isDoNotLeaveEnabled) return
        val isScreenOn = try {
            getSystemService(PowerManager::class.java)?.isInteractive == true
        } catch (_: Exception) {
            false
        }
        if (!isScreenOn) return

        val current = sequence
        if (current != null && current.alarmId == ringing.alarmId) {
            // A sequence for this alarm is already running: it ends with the same check.
            current.bringBackAttemptsLeft = MAX_BRING_BACK_ATTEMPTS
            return
        }
        handler.removeCallbacks(guardStep)
        handler.removeCallbacks(powerMenuTap)
        sequence = GuardSequence(ringing.alarmId).apply { reason = REASON_RING_START }
        handler.postDelayed(guardStep, RING_START_CHECK_DELAY_MILLIS)
    }

    private fun onPowerMenuOpened(alarmId: Long, event: AccessibilityEvent, eventPackage: String) {
        val current = sequence?.takeIf { it.alarmId == alarmId } ?: GuardSequence(alarmId)
        sequence = current
        current.reason = REASON_POWER_MENU
        current.isPowerMenuOpen = true
        current.menuNode = try {
            event.source
        } catch (_: Exception) {
            null
        }
        current.bringBackAttemptsLeft = MAX_BRING_BACK_ATTEMPTS
        handler.removeCallbacks(guardStep)
        handler.removeCallbacks(powerMenuTap)
        current.isTapPending = false

        current.closesByTap = isFocuslessPowerMenu(event, eventPackage)
        if (current.closesByTap) {
            if (current.tapsSent >= MAX_POWER_MENU_TAPS) {
                AlarmEventLog.log(this, "POWER_MENU_GAVE_UP") {
                    "alarmId=$alarmId taps=${current.tapsSent} reason=max_taps"
                }
                current.isPowerMenuOpen = false
                handler.post(guardStep)
                return
            }
            // A moment for the menu to lay out and attach its touch listener:
            current.isTapPending = true
            handler.postDelayed(powerMenuTap, POWER_MENU_TAP_DELAY_MILLIS)
        } else {
            // Back only; see the class comment for why there's no CLOSE_SYSTEM_DIALOGS broadcast.
            performGlobalAction(GLOBAL_ACTION_BACK)
            current.backsSent = 1
            current.backRetriesLeft = MAX_BACK_RETRIES
            handler.postDelayed(guardStep, POWER_MENU_RECHECK_MILLIS)
        }
    }

    private fun onOtherAppInFront(alarmId: Long) {
        val current = sequence
        if (current != null && current.alarmId == alarmId) {
            current.bringBackAttemptsLeft = MAX_BRING_BACK_ATTEMPTS
            if (current.isTapPending) {
                // Another window came after the power menu: no tap may follow it.
                handler.removeCallbacks(powerMenuTap)
                current.isTapPending = false
                current.isPowerMenuOpen = false
                AlarmEventLog.log(this, "POWER_MENU_TAP_SKIPPED") {
                    "alarmId=$alarmId reason=other_window"
                }
                handler.removeCallbacks(guardStep)
                handler.postDelayed(guardStep, LEFT_APP_CHECK_DELAY_MILLIS)
            }
            // Otherwise the sequence's timer keeps going.
            return
        }
        handler.removeCallbacks(powerMenuTap)
        sequence = GuardSequence(alarmId)
        handler.removeCallbacks(guardStep)
        // A moment for the alarm screen's own pause to be seen before checking what's in front:
        handler.postDelayed(guardStep, LEFT_APP_CHECK_DELAY_MILLIS)
    }

    /**
     * Taps an empty spot of the focusless power menu, which closes it. A tap that misses the menu
     * would land on whatever is below, so it's sent only when the menu's window event is recent
     * and no other window event came since, and never onto a clickable part of our own screen.
     */
    private fun tryTapPowerMenu() {
        val current = sequence ?: return
        current.isTapPending = false
        if (!isStillRinging(current)) return

        val evidenceAge = SystemClock.elapsedRealtime() - powerMenuSeenAt
        if (powerMenuSeenAt == 0L || evidenceAge > POWER_MENU_EVIDENCE_MAX_AGE_MILLIS) {
            AlarmEventLog.log(this, "POWER_MENU_TAP_SKIPPED") {
                "alarmId=${current.alarmId} reason=no_evidence" +
                        (if (powerMenuSeenAt == 0L) "" else " ageMs=$evidenceAge")
            }
            finishPowerMenuStep(current)
            return
        }

        val point = chooseTapPoint(current.menuNode)
        if (point == null) {
            AlarmEventLog.log(this, "POWER_MENU_TAP_SKIPPED") {
                "alarmId=${current.alarmId} reason=no_safe_point"
            }
            finishPowerMenuStep(current)
            return
        }

        current.tapsSent++
        val (x, y) = point
        val gesture = GestureDescription.Builder()
            .addStroke(
                GestureDescription.StrokeDescription(
                    Path().apply { moveTo(x.toFloat(), y.toFloat()) },
                    0L,
                    TAP_DURATION_MILLIS
                )
            )
            .build()
        val callback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) =
                logTap(current, x, y, "completed")

            override fun onCancelled(gestureDescription: GestureDescription?) =
                logTap(current, x, y, "cancelled")
        }
        val isDispatched = try {
            dispatchGesture(gesture, callback, handler)
        } catch (_: Exception) {
            false
        }
        if (!isDispatched) logTap(current, x, y, "not_dispatched")
        handler.postDelayed(guardStep, POWER_MENU_RECHECK_MILLIS)
    }

    private fun logTap(current: GuardSequence, x: Int, y: Int, gestureResult: String) {
        AlarmEventLog.log(this, "POWER_MENU_TAP") {
            "$x,$y alarmId=${current.alarmId} tap=${current.tapsSent} gesture=$gestureResult"
        }
    }

    /** Ends the power menu step without a re-check and moves on to the bring-back check. */
    private fun finishPowerMenuStep(current: GuardSequence) {
        current.isPowerMenuOpen = false
        handler.removeCallbacks(guardStep)
        handler.post(guardStep)
    }

    private fun isStillRinging(current: GuardSequence): Boolean {
        val ringing = ringingGuard.ringingAlarm.value
        if (ringing != null && ringing.alarmId == current.alarmId) return true
        sequence = null
        handler.removeCallbacks(guardStep)
        handler.removeCallbacks(powerMenuTap)
        return false
    }

    private fun runGuardStep() {
        val current = sequence ?: return
        if (!isStillRinging(current)) return

        if (current.isPowerMenuOpen) {
            val menuState = powerMenuNodeState(current.menuNode)
            if (!current.closesByTap && menuState == MENU_PRESENT && current.backRetriesLeft > 0) {
                current.backRetriesLeft--
                // The alarm screen ignores Back while ringing, so this can't send it away:
                performGlobalAction(GLOBAL_ACTION_BACK)
                current.backsSent++
                handler.postDelayed(guardStep, POWER_MENU_RECHECK_MILLIS)
                return
            }
            current.isPowerMenuOpen = false
            val how = if (current.closesByTap) "taps=${current.tapsSent}" else "backs=${current.backsSent}"
            val event = if (menuState == MENU_PRESENT) "POWER_MENU_GAVE_UP" else "POWER_MENU_CLOSED"
            AlarmEventLog.log(this, event) {
                "alarmId=${current.alarmId} $how menuNode=$menuState"
            }
        }

        if (AlarmScreenPresence.isAlarmScreenResumed) {
            sequence = null
            return
        }
        if (isPhoneCallActive()) {
            // Never pull the alarm screen over a call (ringing, answered or VoIP). The sequence
            // waits without using attempts and brings the alarm back as usual once the call ends.
            if (!current.isInCallSkipLogged) {
                current.isInCallSkipLogged = true
                AlarmEventLog.log(this, "ALARM_BRING_BACK_SKIPPED") {
                    "alarmId=${current.alarmId} reason=in_call trigger=${current.reason}"
                }
            }
            handler.postDelayed(guardStep, IN_CALL_RECHECK_MILLIS)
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

    /**
     * Whether the menu's node still exists: [MENU_GONE] when it can't be refreshed any more,
     * [MENU_UNKNOWN] without a node. Only used for logging and the Back retries, never to allow a
     * tap (a node of an untracked window may fail to refresh while the menu is still there).
     */
    private fun powerMenuNodeState(node: AccessibilityNodeInfo?): String {
        if (node == null) return MENU_UNKNOWN
        return try {
            if (node.refresh()) MENU_PRESENT else MENU_GONE
        } catch (_: Exception) {
            MENU_UNKNOWN
        }
    }

    /**
     * Picks a point that is empty on the menu and not on (or near) anything clickable of our own
     * screen; null (no tap) when no candidate is safe. Never falls back to anything riskier.
     *
     * - Menu known (at least one clickable menu part found): candidates spread from 50% width, 80% height (the empty
     *   band between Reboot and the "Tips" line), each row trying the middle, left and right;
     *   any candidate on or near a menu part is out.
     * - Menu unknown (the Touch gives no node for it): only the side margins. The Hisense menu
     *   (720x1440) is a centred column: Power off x 280-440 y 400-615 with its label, Reboot
     *   x 280-440 y 705-920, "Tips" full width y 1350-1400. Side margins at y 60-85% are empty;
     *   the centre column (x 25-75%) and y above 90% are never tapped blind.
     */
    private fun chooseTapPoint(menuNode: AccessibilityNodeInfo?): Pair<Int, Int>? {
        val (width, height) = screenSize() ?: return null
        val screenArea = width.toLong() * height
        var hasClickableMenuPart = false
        val menuParts = menuNode?.let { node ->
            nodeRects(topmostAncestor(node)) { rect, part ->
                // Skip the menu's full-screen background: only its buttons and texts count.
                val isPart = rect.width().toLong() * rect.height() < screenArea / 2
                if (isPart && (part.isClickable || part.isLongClickable)) {
                    hasClickableMenuPart = true
                }
                isPart
            }
        }.orEmpty().map { inflated(it, MENU_PART_MARGIN_PX) }
        val ourClickables = ourClickableRects().map { inflated(it, OWN_CLICKABLE_MARGIN_PX) }

        // Known only if its buttons were seen; texts alone could leave the buttons unaccounted.
        val isMenuKnown = hasClickableMenuPart
        val yFractions = if (isMenuKnown) KNOWN_MENU_Y_FRACTIONS else BLIND_Y_FRACTIONS
        val xFractions = if (isMenuKnown) KNOWN_MENU_X_FRACTIONS else BLIND_X_FRACTIONS
        for (yFraction in yFractions) {
            for (xFraction in xFractions) {
                val x = (width * xFraction).toInt()
                val y = (height * yFraction).toInt()
                val isOnMenuPart = menuParts.any { it.contains(x, y) }
                val isOnOurClickable = ourClickables.any { it.contains(x, y) }
                if (!isOnMenuPart && !isOnOurClickable) return x to y
            }
        }
        return null
    }

    /** Bounds of clickable / editable nodes of our own window, if it's the active one. */
    private fun ourClickableRects(): List<Rect> = try {
        val root = rootInActiveWindow
        if (root == null || root.packageName?.toString() != packageName) {
            emptyList()
        } else {
            nodeRects(root) { _, node ->
                node.isClickable || node.isLongClickable || node.isEditable || node.isCheckable
            }
        }
    } catch (_: Exception) {
        emptyList()
    }

    private fun topmostAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo {
        var top = node
        repeat(MAX_ANCESTOR_STEPS) {
            top = top.parent ?: return top
        }
        return top
    }

    /** Screen bounds of [root] and its descendants that pass [include], at most MAX_NODES. */
    private fun nodeRects(
        root: AccessibilityNodeInfo,
        include: (Rect, AccessibilityNodeInfo) -> Boolean
    ): List<Rect> {
        val rects = mutableListOf<Rect>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addLast(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_NODES) {
            val node = queue.removeFirst()
            visited++
            try {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                if (!rect.isEmpty && node.isVisibleToUser && include(rect, node)) rects.add(rect)
                for (index in 0 until node.childCount) {
                    node.getChild(index)?.let { queue.addLast(it) }
                }
            } catch (_: Exception) {
            }
        }
        return rects
    }

    private fun inflated(rect: Rect, margin: Int) =
        Rect(rect.left - margin, rect.top - margin, rect.right + margin, rect.bottom + margin)

    /** The full display size in pixels (the menu covers all of it), or null. */
    private fun screenSize(): Pair<Int, Int>? = try {
        val display = getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        display?.getRealMetrics(metrics)
        val width = if (display != null) metrics.widthPixels else resources.displayMetrics.widthPixels
        val height = if (display != null) metrics.heightPixels else resources.displayMetrics.heightPixels
        if (width > 0 && height > 0) width to height else null
    } catch (_: Exception) {
        null
    }

    /**
     * Whether a phone or VoIP call is ringing or in progress, from the audio mode: needs no
     * permission (the call state API would need READ_PHONE_STATE, which the app doesn't hold).
     * The alarm's own sound never changes the mode.
     */
    private fun isPhoneCallActive(): Boolean = try {
        when (getSystemService(AudioManager::class.java)?.mode) {
            AudioManager.MODE_RINGTONE,
            AudioManager.MODE_IN_CALL,
            AudioManager.MODE_IN_COMMUNICATION,
            AudioManager.MODE_CALL_SCREENING,
            AudioManager.MODE_CALL_REDIRECT,
            AudioManager.MODE_COMMUNICATION_REDIRECT -> true
            else -> false
        }
    } catch (_: Exception) {
        false
    }

    /** Null when started, else the error. */
    private fun startAlarmScreen(alarmId: Long): String? = try {
        startActivity(
            Intent(this, AlarmActivity::class.java).apply {
                putExtra(AlarmActivity.EXTRA_ALARM_ID, alarmId)
                // No EXTRA_LAUNCHED_FROM_MAIN_ACTIVITY: a screen opened from the app keeps that.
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
            // Our own screen in front isn't a power menu, whatever words it shows:
            if (root.packageName?.toString() == packageName) return false
            POWER_MENU_WORDS.any { word -> root.findAccessibilityNodeInfosByText(word).isNotEmpty() }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * A power menu drawn by system_server itself (package "android"), like the Hisense EPD one:
     * it never takes key focus, so Back can't close it. System UI's menus are dialogs that do.
     */
    private fun isFocuslessPowerMenu(event: AccessibilityEvent, eventPackage: String): Boolean =
        eventPackage == "android" ||
                eventPackage.contains("hisense", ignoreCase = true) ||
                event.className?.toString()?.contains("Epd", ignoreCase = true) == true

    private fun isPowerMenuPackage(eventPackage: String): Boolean =
        eventPackage == "android" || eventPackage == SYSTEM_UI_PACKAGE ||
                eventPackage.contains("hisense", ignoreCase = true)

    private fun hasPowerMenuClassName(name: CharSequence?): Boolean {
        val text = name?.toString() ?: return false
        return POWER_MENU_CLASS_HINTS.any { text.contains(it, ignoreCase = true) }
    }

    companion object {
        private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
        private const val REASON_POWER_MENU = "power_menu"
        private const val REASON_LEFT_APP = "left_app"
        private const val REASON_RING_START = "ring_start"
        /** Time for the full-screen intent to show the alarm screen by itself. */
        private const val RING_START_CHECK_DELAY_MILLIS = 1_500L

        private const val MENU_PRESENT = "present"
        private const val MENU_GONE = "gone"
        private const val MENU_UNKNOWN = "unknown"

        /** Time for the power menu to close before it is checked again. */
        private const val POWER_MENU_RECHECK_MILLIS = 300L
        private const val MAX_BACK_RETRIES = 2

        /** One tap, plus one retry if the menu sends another window event. */
        private const val MAX_POWER_MENU_TAPS = 2
        private const val POWER_MENU_TAP_DELAY_MILLIS = 150L
        private const val POWER_MENU_EVIDENCE_MAX_AGE_MILLIS = 500L
        private const val TAP_DURATION_MILLIS = 50L
        private const val MENU_PART_MARGIN_PX = 16
        private const val OWN_CLICKABLE_MARGIN_PX = 32
        /** Tap candidates when the menu's own nodes are known (they're avoided). */
        private val KNOWN_MENU_Y_FRACTIONS =
            listOf(0.80, 0.77, 0.83, 0.74, 0.86, 0.71, 0.89, 0.68, 0.92)
        private val KNOWN_MENU_X_FRACTIONS = listOf(0.50, 0.20, 0.80)
        /** Tap candidates without menu nodes: side margins only, see [chooseTapPoint]. */
        private val BLIND_Y_FRACTIONS = listOf(0.80, 0.75, 0.85, 0.70, 0.60)
        private val BLIND_X_FRACTIONS = listOf(0.10, 0.90, 0.15, 0.85)
        private const val MAX_ANCESTOR_STEPS = 20
        /** Each node is a cross-process call on the main thread: keep walks short. */
        private const val MAX_NODES = 150

        private const val LEFT_APP_CHECK_DELAY_MILLIS = 200L
        /** Bring-back attempts per sequence, BRING_BACK_RECHECK_MILLIS apart (about 2 s). */
        private const val MAX_BRING_BACK_ATTEMPTS = 3
        private const val BRING_BACK_RECHECK_MILLIS = 700L
        /** How often a sequence waiting out a phone call checks whether the call ended. */
        private const val IN_CALL_RECHECK_MILLIS = 5_000L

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
