package com.sweak.qralarm.eink.guard

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.sweak.qralarm.eink.settings.EInkSettingsRepository
import com.sweak.qralarm.eink.shizuku.ShizukuGranter
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * Runs every ~15 minutes (WorkManager survives process death): re-registers dropped alarms,
 * restarts the guard service and quietly re-applies Shizuku grants if something was revoked.
 */
class AlarmHealthWorker(
    appContext: Context,
    params: WorkerParameters
) : Worker(appContext, params) {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Dependencies {
        fun alarmGuard(): AlarmGuard
        fun shizukuGranter(): ShizukuGranter
        fun eInkSettingsRepository(): EInkSettingsRepository
    }

    // Worker.doWork runs on WorkManager's background executor, so blocking here is fine.
    override fun doWork(): Result = runBlocking {
        val dependencies =
            EntryPointAccessors.fromApplication(applicationContext, Dependencies::class.java)

        try {
            dependencies.alarmGuard().repairMissingRegistrations()
        } catch (_: Exception) { /* try again next time */
        }

        if (dependencies.eInkSettingsRepository().isShizukuAutoApplyEnabled.first()) {
            try {
                dependencies.shizukuGranter().reapplyQuietlyIfNeeded()
            } catch (_: Throwable) { /* Shizuku went away */
            }
        }

        if (dependencies.alarmGuard().shouldRunFlow().first()) {
            dependencies.alarmGuard().startService()
        }

        Result.success()
    }

    companion object {
        const val UNIQUE_NAME = "QRAlarmEInkHealthCheck"
    }
}
