package com.sweak.qralarm.eink.ringing

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sweak.qralarm.eink.diag.AlarmEventLog
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

@EntryPoint
@InstallIn(SingletonComponent::class)
interface AlarmBackGuardDependencies {
    fun ringingGuard(): EInkRingingGuard
}

/**
 * E-ink fork: while [alarmId] rings, Back does nothing on the main alarm screen.
 *
 * Upstream has no Back handling there, so Back fell through to the activity and finished it: the
 * alarm kept ringing with no screen to stop it. A ringing alarm can only be stopped from this
 * screen, so Back never closes it (the accessibility service's own Back can't either).
 *
 * Call it inside the main alarm screen's nav entry only: sub-screens (code prompt, scanner) leave
 * that entry, so there Back still returns to the main alarm screen as upstream does. Once the
 * alarm stops or snoozes, Back works as upstream again.
 */
@Composable
fun BlockBackWhileRinging(alarmId: Long) {
    val context = LocalContext.current
    val ringingGuard = remember(context) {
        EntryPointAccessors.fromApplication(
            context.applicationContext,
            AlarmBackGuardDependencies::class.java
        ).ringingGuard()
    }
    val ringingAlarm by ringingGuard.ringingAlarm.collectAsStateWithLifecycle()

    BackHandler(enabled = ringingAlarm?.alarmId == alarmId) {
        AlarmEventLog.log(context, "ALARM_BACK_BLOCKED") { "alarmId=$alarmId" }
    }
}
