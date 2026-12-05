package com.sweak.qralarm.app

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.compose.ui.graphics.toArgb
import androidx.work.Configuration
import com.sweak.qralarm.R
import com.sweak.qralarm.alarm.ALARM_NOTIFICATION_CHANNEL_ID
import com.sweak.qralarm.alarm.ALARM_SET_INDICATION_NOTIFICATION_CHANNEL_ID
import com.sweak.qralarm.core.designsystem.theme.IS_EINK_THEME_FORCED
import com.sweak.qralarm.core.designsystem.theme.Jacarta
import com.sweak.qralarm.eink.accessibility.AlarmScreenPresence
import com.sweak.qralarm.eink.diag.AlarmEventLog
import com.sweak.qralarm.eink.guard.AlarmGuard
import com.sweak.qralarm.eink.guard.AlarmReconciler
import com.sweak.qralarm.eink.ringing.EInkRingingGuard
import com.sweak.qralarm.eink.settings.EInkSettingsRepository
import com.sweak.qralarm.eink.shizuku.ShizukuGranter
import com.sweak.qralarm.eink.ui.EInkMotion
import com.sweak.qralarm.features.widget.QRAlarmWidgetUpdater
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.sweak.qralarm.sync.SyncCoordinator
import javax.inject.Inject

@HiltAndroidApp
class QRAlarmApplication : Application(), Configuration.Provider {

    @Inject
    lateinit var notificationManager: NotificationManager

    @Inject
    lateinit var widgetUpdater: QRAlarmWidgetUpdater

    @Inject
    lateinit var alarmGuard: AlarmGuard

    @Inject
    lateinit var shizukuGranter: ShizukuGranter

    @Inject
    lateinit var eInkSettingsRepository: EInkSettingsRepository

    @Inject
    lateinit var syncCoordinator: SyncCoordinator

    @Inject
    lateinit var alarmReconciler: AlarmReconciler

    @Inject
    lateinit var eInkRingingGuard: EInkRingingGuard

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()

        // E-ink fork: diagnostics event log (also why the previous process ended):
        AlarmEventLog.logProcessStart(this)
        // E-ink fork: process-wide "alarm screen in front", before any activity or service starts:
        AlarmScreenPresence.register(this)

        // E-ink fork: no animations anywhere in the app's own screens:
        if (IS_EINK_THEME_FORCED) EInkMotion.install()

        createNotificationChannels()
        widgetUpdater.startObserving()
        startEInkGuard()
        // E-ink fork: re-arm alarms the firmware may have stripped while the app was stopped:
        reconcileAlarmsOnStart()
        // E-ink fork: drop the Do Not Disturb rule older builds left on (Android 15+, binder call):
        applicationScope.launch(Dispatchers.IO) { eInkRingingGuard.removeLeftoverImplicitDndRule() }
        // Phone <-> Touch sync (does nothing until paired):
        syncCoordinator.onAppStart()
    }

    /**
     * E-ink fork: keeps the guard service running whenever an alarm is enabled, snoozed or ringing, and
     * quietly re-applies Shizuku grants if the firmware revoked any of them.
     */
    private fun startEInkGuard() {
        applicationScope.launch {
            alarmGuard.shouldRunFlow().collect { shouldRun ->
                if (shouldRun) alarmGuard.startService() else alarmGuard.stopService()
            }
        }
        applicationScope.launch {
            alarmGuard.schedulePeriodicCheck()
            if (eInkSettingsRepository.isShizukuAutoApplyEnabled.first()) {
                try {
                    shizukuGranter.reapplyQuietlyIfNeeded()
                } catch (_: Throwable) { /* Shizuku not available */
                }
            }
        }
    }

    /** E-ink fork: off the main thread, never blocking onCreate. */
    private fun reconcileAlarmsOnStart() {
        applicationScope.launch(Dispatchers.IO) {
            try {
                alarmReconciler.reconcile(reason = AlarmReconciler.REASON_PROCESS_START)
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                // The health check retries within 15 minutes.
                AlarmEventLog.log(this@QRAlarmApplication, "RECONCILE_START_FAILED") {
                    "error=${exception.javaClass.simpleName}"
                }
            }
        }
    }

    // The androidx-startup WorkManagerInitializer doesn't run in a process started during
    // Direct Boot, so WorkManager (used by Glance) has to initialize on demand instead.
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().build()

    private fun createNotificationChannels() {
        val alarmNotificationChannel = NotificationChannel(
            ALARM_NOTIFICATION_CHANNEL_ID,
            getString(R.string.alarm_notification_channel_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            enableLights(true)
            setSound(null, null)
            description = getString(R.string.alarm_notification_channel_description)
            lightColor = Jacarta.toArgb()
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }

        val alarmSetIndicationNotificationChannel = NotificationChannel(
            ALARM_SET_INDICATION_NOTIFICATION_CHANNEL_ID,
            getString(R.string.alarm_set_indication_notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            setSound(null, null)
            description =
                getString(R.string.alarm_set_indication_notification_channel_description)
        }

        notificationManager.createNotificationChannels(
            listOf(alarmNotificationChannel, alarmSetIndicationNotificationChannel)
        )
    }
}