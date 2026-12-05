package com.sweak.qralarm.eink.missed

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import androidx.core.app.NotificationCompat
import com.sweak.qralarm.R
import com.sweak.qralarm.app.activity.MainActivity
import com.sweak.qralarm.core.domain.alarm.Alarm
import com.sweak.qralarm.core.domain.user.UserDataRepository
import com.sweak.qralarm.eink.diag.AlarmEventLog
import com.sweak.qralarm.eink.diag.DiagStorage
import com.sweak.qralarm.eink.guard.DeliveryTiming
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Clock
import java.util.Date
import javax.inject.Inject

/**
 * E-ink fork: a delivery that AlarmDeliveryValidator stopped because it came too late (more than
 * its 10-minute window, e.g. Hisense froze the app overnight and thawed it in the morning) used to
 * vanish without a trace. This reports it: an `ALARM_MISSED` event, a heads-up notification
 * (no sound or vibration of its own) and upstream's "alarm missed" flag, which shows the home
 * screen's missed-alarm dialog.
 *
 * Only reports; the alarm itself is still handled by the service's regular stop path
 * (HandleEarlyStoppedAlarm), so its state afterwards is unchanged.
 */
class MissedAlarmNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val clock: Clock,
    private val userDataRepository: UserDataRepository
) {
    /**
     * Call for a delivery of [alarm] that was stopped instead of ringing, before the alarm is
     * advanced (its stored time is the one that was missed). Early deliveries are ignored.
     */
    suspend fun reportIfLate(alarm: Alarm, isSnoozeAlarm: Boolean?) {
        // The same scheduled time the validator checked:
        val scheduledMillis = DeliveryTiming.scheduledTimeInMillis(alarm, isSnoozeAlarm) ?: return
        val lateMillis = clock.millis() - scheduledMillis

        // A stopped delivery that isn't late came too early, which is not a missed alarm:
        if (lateMillis <= 0) return

        AlarmEventLog.log(context, "ALARM_MISSED") {
            "id=${alarm.alarmId} isSnooze=$isSnoozeAlarm " +
                    "scheduled=${DiagStorage.isoLocal(scheduledMillis)} late=${lateMillis}ms"
        }

        try {
            val time = DateFormat.getTimeFormat(context).format(Date(scheduledMillis))
            val lateMinutes = lateMillis / 60_000L
            postNotification(
                alarmId = alarm.alarmId,
                text = "Missed alarm: $time rang $lateMinutes min late and was skipped. Open QRAlarm."
            )
        } catch (exception: Exception) {
            // Reporting must never break the stop path that reschedules the alarm:
            AlarmEventLog.log(context, "ALARM_MISSED_NOTIFY_FAILED") { exception.toString() }
        }

        try {
            userDataRepository.setAlarmMissedDetected(detected = true)
        } catch (exception: Exception) {
            // A DataStore error must not stop the service's stop path either:
            AlarmEventLog.log(context, "ALARM_MISSED_FLAG_FAILED") { exception.toString() }
        }
    }

    /**
     * A ring of [alarmId] that another alarm took over before it was stopped (RingTakeover). If
     * [willRingAgain] (its re-ring is owed, OwedRingRearm), the notice says so; it is cancelled
     * once the re-ring is armed (the upcoming-alarm notification takes over) or no longer owed
     * ([cancelTakenOverNotice]). Otherwise (the owed entry couldn't be written) it is a plain
     * missed notice. No sound or vibration. Its own tag, so it never replaces or cancels a late
     * delivery's missed notice. The home screen's "alarm missed" flag isn't set: that dialog is
     * about the app being killed.
     */
    fun reportTakenOver(alarmId: Long, willRingAgain: Boolean) {
        try {
            val time = DateFormat.getTimeFormat(context).format(Date(clock.millis()))
            if (willRingAgain) {
                postNotification(
                    alarmId = alarmId,
                    title = "Alarm interrupted",
                    text = "Another alarm took over at $time before this one was stopped. It " +
                            "will ring again about a minute after the other alarm ends.",
                    tag = TAKEN_OVER_NOTIFICATION_TAG
                )
            } else {
                postNotification(
                    alarmId = alarmId,
                    text = "Missed alarm: another alarm took over at $time before this one was " +
                            "stopped, so it stopped ringing. Open QRAlarm.",
                    tag = TAKEN_OVER_NOTIFICATION_TAG
                )
            }
        } catch (exception: Exception) {
            // Reporting must never break the ring that took over:
            AlarmEventLog.log(context, "ALARM_MISSED_NOTIFY_FAILED") { exception.toString() }
        }
    }

    /** A taken-over ring that is dropped as too old instead of being rung again (OwedRingRearm). */
    fun reportTakenOverNotRungAgain(alarmId: Long) {
        try {
            postNotification(
                alarmId = alarmId,
                text = "Missed alarm: another alarm took over before this one was stopped, and " +
                        "it was too long ago to ring it again. Open QRAlarm.",
                tag = TAKEN_OVER_NOTIFICATION_TAG
            )
        } catch (exception: Exception) {
            AlarmEventLog.log(context, "ALARM_MISSED_NOTIFY_FAILED") { exception.toString() }
        }
    }

    /** Removes the notice of [reportTakenOver]; a late delivery's missed notice stays. */
    fun cancelTakenOverNotice(alarmId: Long) {
        try {
            context.getSystemService(NotificationManager::class.java)
                ?.cancel(TAKEN_OVER_NOTIFICATION_TAG, alarmId.toInt())
        } catch (_: Exception) {
        }
    }

    private fun postNotification(
        alarmId: Long,
        text: String,
        title: String = "Missed alarm",
        tag: String = NOTIFICATION_TAG
    ) {
        val notificationManager =
            context.getSystemService(NotificationManager::class.java) ?: return
        createChannel(notificationManager)

        val contentIntent = PendingIntent.getActivity(
            context,
            CONTENT_INTENT_REQUEST_CODE,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_qralarm)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setWhen(clock.millis())
            .setShowWhen(true)
            .build()

        // Tagged, so the per-alarm id never collides with the app's untagged notification ids:
        notificationManager.notify(tag, alarmId.toInt(), notification)
    }

    private fun createChannel(notificationManager: NotificationManager) {
        notificationManager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "Missed alarms",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Tells you when an alarm came too late to ring and was skipped."
                setSound(null, null)
                enableVibration(false)
            }
        )
    }

    private companion object {
        const val CHANNEL_ID = "QRAlarmMissedAlarmChannelId"
        const val NOTIFICATION_TAG = "missed_alarm"
        const val TAKEN_OVER_NOTIFICATION_TAG = "taken_over_alarm"
        const val CONTENT_INTENT_REQUEST_CODE = 4712
    }
}
