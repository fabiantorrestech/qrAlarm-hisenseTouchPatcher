package com.sweak.qralarm.alarm.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.sweak.qralarm.core.domain.alarm.RescheduleAlarms
import com.sweak.qralarm.eink.diag.AlarmEventLog
import com.sweak.qralarm.eink.guard.AlarmGuard
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class AlarmReschedulingReceiver : BroadcastReceiver() {

    private val receiverScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    @Inject
    lateinit var rescheduleAlarms: RescheduleAlarms

    @Inject
    lateinit var alarmGuard: AlarmGuard

    private val intentActionsToFilter = listOf(
        "android.intent.action.BOOT_COMPLETED",
        "android.intent.action.LOCKED_BOOT_COMPLETED",
        "android.intent.action.ACTION_BOOT_COMPLETED",
        "android.intent.action.REBOOT",
        "android.intent.action.QUICKBOOT_POWERON",
        "com.htc.intent.action.QUICKBOOT_POWERON",
        "android.intent.action.MY_PACKAGE_REPLACED",
        "android.intent.action.TIME_SET",
        "android.intent.action.DATE_CHANGED",
        "android.intent.action.TIMEZONE_CHANGED"
    )

    override fun onReceive(context: Context, intent: Intent) {
        // E-ink fork: diagnostics event log:
        AlarmEventLog.log(context, "RESCHEDULE_RECEIVER", "action=${intent.action}")
        if (intent.action in intentActionsToFilter) {
            val pendingResult = goAsync()

            receiverScope.launch {
                try {
                    rescheduleAlarms()
                    // E-ink fork: start the guard right after boot (an allowed FGS start).
                    alarmGuard.sync()
                } finally {
                    pendingResult.finish()
                }
            }
        }
    }
}