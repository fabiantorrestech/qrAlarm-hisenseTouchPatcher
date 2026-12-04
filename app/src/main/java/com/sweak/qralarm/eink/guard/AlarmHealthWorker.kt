package com.sweak.qralarm.eink.guard

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.sweak.qralarm.core.domain.alarm.AlarmsRepository
import com.sweak.qralarm.eink.accessibility.EInkAccessibilityService
import com.sweak.qralarm.eink.diag.AlarmEventLog
import com.sweak.qralarm.eink.settings.EInkSettingsRepository
import com.sweak.qralarm.eink.shizuku.ShizukuGranter
import com.sweak.qralarm.sync.SyncCoordinator
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * Runs every ~15 minutes (WorkManager survives process death): re-arms every alarm that should
 * ring (see [AlarmReconciler]), restarts the guard service and quietly re-applies Shizuku grants
 * if something was revoked.
 */
class AlarmHealthWorker(
    appContext: Context,
    params: WorkerParameters
) : Worker(appContext, params) {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Dependencies {
        fun alarmGuard(): AlarmGuard
        fun alarmReconciler(): AlarmReconciler
        fun shizukuGranter(): ShizukuGranter
        fun eInkSettingsRepository(): EInkSettingsRepository
        fun alarmsRepository(): AlarmsRepository
        fun syncCoordinator(): SyncCoordinator
    }

    // Worker.doWork runs on WorkManager's background executor, so blocking here is fine.
    override fun doWork(): Result = runBlocking {
        val dependencies =
            EntryPointAccessors.fromApplication(applicationContext, Dependencies::class.java)

        // Logs its own RECONCILE line; a failure is noted in HEALTH_CHECK below:
        val reconcileFailed = try {
            dependencies.alarmReconciler().reconcile(reason = "health_check")
            false
        } catch (_: Exception) { /* try again next time */
            true
        }

        if (dependencies.eInkSettingsRepository().isShizukuAutoApplyEnabled.first()) {
            try {
                dependencies.shizukuGranter().reapplyQuietlyIfNeeded()
            } catch (_: Throwable) { /* Shizuku went away */
            }
            // Android turns accessibility services off after some updates and crashes; switch
            // ours back on if an enabled alarm uses Power-off guard or Do not leave alarm:
            try {
                val needsService = dependencies.alarmsRepository().getAllAlarms().first().any {
                    it.isAlarmEnabled && it.isUsingCode && it.einkOptions.needsAccessibilityService
                }
                val granter = dependencies.shizukuGranter()
                if (needsService && !EInkAccessibilityService.isEnabled(applicationContext) &&
                    granter.status() == ShizukuGranter.Status.Ready
                ) {
                    granter.runCommands(granter.specialFeatureCommands())
                }
            } catch (_: Throwable) {
            }
        }

        // Phone <-> Touch sync: settings changes and the missed-alarm watchdog's schedule.
        try {
            dependencies.syncCoordinator().periodicSync()
        } catch (_: Throwable) {
        }

        val shouldRunGuard = dependencies.alarmGuard().shouldRunFlow().first()
        AlarmEventLog.log(applicationContext, "HEALTH_CHECK", "reconcileFailed=$reconcileFailed guardShouldRun=$shouldRunGuard")
        if (shouldRunGuard) {
            dependencies.alarmGuard().startService()
        }

        Result.success()
    }

    companion object {
        const val UNIQUE_NAME = "QRAlarmEInkHealthCheck"
    }
}
