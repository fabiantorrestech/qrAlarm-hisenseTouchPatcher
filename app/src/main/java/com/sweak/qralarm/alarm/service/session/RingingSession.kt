package com.sweak.qralarm.alarm.service.session

import androidx.annotation.MainThread
import androidx.core.net.toUri
import com.sweak.qralarm.core.domain.alarm.Alarm
import com.sweak.qralarm.core.ui.sound.AlarmRingtonePlayer
import com.sweak.qralarm.eink.diag.SilentTestMode
import javax.inject.Inject
import javax.inject.Provider

@MainThread
class RingingSession private constructor(
    val alarm: Alarm,
    private val alarmRingtonePlayer: AlarmRingtonePlayer,
    private val alarmMuteController: AlarmMuteController,
    private val alarmVolumeController: AlarmVolumeController,
    private val silentTestMode: SilentTestMode
) {
    private var isStopped = false

    // E-ink fork: silent test mode, decided once when the ring starts and kept for all of it.
    var isSilentTest = false
        private set

    fun start() {
        // E-ink fork: no sound, vibration or volume change while testing:
        isSilentTest = silentTestMode.beginRing(alarm.alarmId)

        alarmMuteController.start(
            stopRinging = { alarmRingtonePlayer.stop() },
            resumeRinging = { play() }
        )

        alarmVolumeController.start(alarm = alarm, isSilentTest = isSilentTest)

        play()
    }

    fun stop() {
        if (isStopped) return
        isStopped = true

        alarmMuteController.stop()

        alarmRingtonePlayer.apply {
            stop()
            onDestroy()
        }

        alarmVolumeController.stop()
        // E-ink fork: ends the silent test banner of this ring:
        silentTestMode.endRing(alarm.alarmId)
    }

    private fun play() {
        if (isStopped) return
        // E-ink fork: silent test: the player isn't touched at all (not even its error fallback):
        if (isSilentTest) return

        if (alarm.ringtone == Alarm.Ringtone.CUSTOM_SOUND) {
            if (alarm.customRingtoneUriString != null) {
                alarmRingtonePlayer.playAlarmRingtone(
                    alarmRingtoneUri = alarm.customRingtoneUriString.toUri(),
                    volumeIncreaseSeconds = alarm.gentleWakeUpDurationInSeconds
                )
            } else {
                alarmRingtonePlayer.playAlarmRingtone(
                    ringtone = Alarm.Ringtone.GENTLE_GUITAR,
                    volumeIncreaseSeconds = alarm.gentleWakeUpDurationInSeconds
                )
            }
        } else {
            alarmRingtonePlayer.playAlarmRingtone(
                ringtone = alarm.ringtone,
                volumeIncreaseSeconds = alarm.gentleWakeUpDurationInSeconds
            )
        }

        if (alarm.areVibrationsEnabled) {
            alarmRingtonePlayer.startVibration(alarm.gentleWakeUpDurationInSeconds)
        }
    }

    class Factory @Inject constructor(
        private val alarmRingtonePlayerProvider: Provider<AlarmRingtonePlayer>,
        private val alarmMuteController: AlarmMuteController,
        private val alarmVolumeController: AlarmVolumeController,
        private val silentTestMode: SilentTestMode
    ) {
        fun create(alarm: Alarm) = RingingSession(
            alarm = alarm,
            alarmRingtonePlayer = alarmRingtonePlayerProvider.get(),
            alarmMuteController = alarmMuteController,
            alarmVolumeController = alarmVolumeController,
            silentTestMode = silentTestMode
        )
    }
}
