package com.sweak.qralarm.eink.guard

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.text.format.DateFormat
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.sweak.qralarm.R
import com.sweak.qralarm.app.activity.MainActivity
import com.sweak.qralarm.core.domain.alarm.AlarmsRepository
import com.sweak.qralarm.eink.diag.AlarmEventLog
import com.sweak.qralarm.eink.diag.SilentTestMode
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.Date
import javax.inject.Inject

/**
 * A low-priority foreground service whose only job is to keep this app's process "in use", so
 * aggressive firmware doesn't kill it overnight. It shows when the next alarm will ring.
 */
@AndroidEntryPoint
class AlarmGuardService : Service() {

    @Inject
    lateinit var alarmsRepository: AlarmsRepository

    @Inject
    lateinit var alarmGuard: AlarmGuard

    @Inject
    lateinit var notificationManager: NotificationManager

    @Inject
    lateinit var silentTestMode: SilentTestMode

    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var isObserving = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        AlarmEventLog.log(this, "GUARD_START", "startId=$startId flags=$flags restarted=${intent == null}")
        createChannel()
        enterForeground(buildNotification(nextRingTime = null))

        if (!isObserving) {
            isObserving = true
            serviceScope.launch {
                combine(
                    alarmsRepository.getAllAlarms(),
                    alarmGuard.shouldRunFlow()
                ) { alarms, shouldRun -> AlarmGuard.nextRingTime(alarms) to shouldRun }
                    .collect { (nextRingTime, shouldRun) ->
                        if (!shouldRun) {
                            stopSelf()
                        } else {
                            notificationManager.notify(NOTIFICATION_ID, buildNotification(nextRingTime))
                        }
                    }
            }
        }

        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // Swiping the app away from recents shouldn't end the guard:
        alarmGuard.startService()
    }

    override fun onDestroy() {
        AlarmEventLog.log(this, "GUARD_STOP")
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun enterForeground(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: Exception) {
            stopSelf()
        }
    }

    private fun createChannel() {
        notificationManager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "Alarm guard",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps QRAlarm running so alarms aren't killed overnight."
                setSound(null, null)
                setShowBadge(false)
            }
        )
    }

    private fun buildNotification(nextRingTime: Long?): Notification {
        val alarmText = if (nextRingTime != null) {
            val date = Date(nextRingTime)
            val day = DateFormat.format("EEE", date)
            val time = DateFormat.getTimeFormat(this).format(date)
            "Next alarm: $day $time"
        } else {
            "Watching your alarms"
        }
        // Checked whenever the notification is rebuilt (start, alarm changes):
        val text = if (silentTestMode.isActive()) "SILENT TEST · $alarmText" else alarmText

        val contentIntent = PendingIntent.getActivity(
            this,
            NOTIFICATION_ID,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_qralarm)
            .setContentTitle("Alarm guard is on")
            .setContentText(text)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "QRAlarmGuardChannelId"
        const val NOTIFICATION_ID = 4711
    }
}
