package com.sweak.qralarm.eink.guard

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.os.UserManagerCompat
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import com.sweak.qralarm.alarm.service.AlarmService
import com.sweak.qralarm.core.domain.alarm.Alarm
import com.sweak.qralarm.core.domain.alarm.AlarmsRepository
import com.sweak.qralarm.eink.settings.EInkSettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps alarms alive on firmware that kills background apps: a persistent foreground service
 * while any alarm is enabled, snoozed or ringing, plus a 15-minute WorkManager check that re-arms alarms the system
 * dropped (e.g. after a force stop by a "battery saver"; see [AlarmReconciler]).
 */
@Singleton
class AlarmGuard @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val alarmsRepository: AlarmsRepository,
    private val settings: EInkSettingsRepository
) {
    /**
     * Emits whether the guard service should currently run: while an alarm is guarded, and also
     * while one rings. A one-time alarm is switched off when it rings, and AlarmService isn't
     * sticky, so without the guard nothing would restart the process to resume that ring
     * (eink/ringing/RingResume.kt). A stale running flag is cleared by RunningFlagCheck at the
     * next reconcile (process start, health check), which then lets the guard stop.
     */
    fun shouldRunFlow(): Flow<Boolean> =
        combine(alarmsRepository.getAllAlarms(), settings.isGuardServiceEnabled) { alarms, enabled ->
            enabled && alarms.any { it.isGuarded() || it.isAlarmRunning }
        }.distinctUntilChanged()

    suspend fun sync() {
        val shouldRun = shouldRunFlow().first()
        if (shouldRun) startService() else stopService()
        schedulePeriodicCheck()
    }

    fun startService() {
        try {
            ContextCompat.startForegroundService(
                context,
                Intent(context, AlarmGuardService::class.java)
            )
        } catch (exception: Exception) {
            // Android 12+ refuses foreground-service starts from the background unless the app
            // is exempt from battery optimization; the next foreground start will retry.
            Log.w(TAG, "Couldn't start the alarm guard service", exception)
        }
    }

    fun stopService() {
        context.stopService(Intent(context, AlarmGuardService::class.java))
    }

    fun schedulePeriodicCheck() {
        // WorkManager's database lives in credential-protected storage:
        if (!UserManagerCompat.isUserUnlocked(context)) return
        try {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                AlarmHealthWorker.UNIQUE_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequest.Builder(
                    AlarmHealthWorker::class.java, 15, TimeUnit.MINUTES
                ).build()
            )
        } catch (exception: Exception) {
            Log.w(TAG, "Couldn't schedule the alarm health check", exception)
        }
    }

    /**
     * Whether the alarm's PendingIntent still exists. AlarmManager's own registration can't be
     * seen from the app, so this is the closest check available.
     */
    fun isRegistered(alarmId: Long): Boolean =
        PendingIntent.getForegroundService(
            context,
            alarmId.toInt(),
            Intent(context, AlarmService::class.java),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        ) != null

    companion object {
        private const val TAG = "AlarmGuard"

        fun Alarm.isGuarded(): Boolean = isAlarmEnabled || snoozeConfig.isAlarmSnoozed

        /** Next time any guarded alarm will ring, or null. */
        fun nextRingTime(alarms: List<Alarm>): Long? = alarms
            .filter { it.isGuarded() }
            .mapNotNull {
                if (it.snoozeConfig.isAlarmSnoozed) it.snoozeConfig.nextSnoozedAlarmTimeInMillis
                else it.nextAlarmTimeInMillis
            }
            .minOrNull()
    }
}
