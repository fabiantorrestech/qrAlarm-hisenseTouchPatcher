package com.sweak.qralarm.eink.accessibility

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.sweak.qralarm.alarm.activity.AlarmActivity

/**
 * E-ink fork: whether an alarm screen (any [AlarmActivity], on any of its screens: main, code
 * entry, emergency task) of this app is resumed, i.e. in front and not covered by another app.
 *
 * Process-wide, registered once by the Application before any activity or service of the process
 * is created, so it's already correct when the accessibility service is (re)created. A tracker
 * owned by the service started out "not resumed" on every re-bind and brought the alarm screen
 * back over itself each time.
 *
 * Counts resumed instances rather than holding a flag, so two alarm screens handing over to each
 * other can't leave it wrong whatever order their pause and resume arrive in. Main thread only.
 */
object AlarmScreenPresence : Application.ActivityLifecycleCallbacks {

    private var resumedAlarmScreens = 0
    private var isRegistered = false

    val isAlarmScreenResumed: Boolean
        get() = resumedAlarmScreens > 0

    /** Called once from Application.onCreate; later calls do nothing. */
    fun register(application: Application) {
        if (isRegistered) return
        isRegistered = true
        application.registerActivityLifecycleCallbacks(this)
    }

    override fun onActivityResumed(activity: Activity) {
        if (activity is AlarmActivity) resumedAlarmScreens++
    }

    override fun onActivityPaused(activity: Activity) {
        if (activity is AlarmActivity) {
            resumedAlarmScreens = (resumedAlarmScreens - 1).coerceAtLeast(0)
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
