package com.sweak.qralarm.eink.alarm

import com.sweak.qralarm.features.add_edit_alarm.model.AlarmDraft
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DecimalStyle

/**
 * E-ink fork: AM/PM guard for the alarm editor. An alarm set to 9:02 PM when 9:02 AM was meant
 * does not ring in the morning, so the editor names the part of the day under the time and asks
 * before saving any PM time.
 */

/** "in the morning" 4:00-11:59, "in the afternoon" 12:00-17:59, "at night" 18:00-3:59. */
fun timeOfDayLabel(hourOfDay: Int): String = when (hourOfDay) {
    in 4..11 -> "in the morning"
    in 12..17 -> "in the afternoon"
    else -> "at night"
}

/** Any PM time (12:00-23:59) asks for confirmation before the editor saves it. */
fun needsPmConfirmation(hourOfDay: Int): Boolean = hourOfDay in 12..23

/** The PM time the editor is asking about; the "change" option is the same time 12 hours earlier. */
data class PmConfirmation(
    val hourOfDay: Int,
    val minute: Int
) {
    val amHourOfDay: Int
        get() = hourOfDay - 12
}

/** The PM time to ask about, or null when the draft's time needs no confirmation. */
fun pmConfirmationFor(draft: AlarmDraft): PmConfirmation? {
    val hourOfDay = draft.alarmHourOfDay ?: return null
    val minute = draft.alarmMinute ?: return null
    return if (needsPmConfirmation(hourOfDay)) PmConfirmation(hourOfDay, minute) else null
}

/** Like upstream's time text, but 12-hour times have no leading zero: "9:02 PM", not "09:02 PM". */
fun formatClockTime(hourOfDay: Int, minute: Int, is24HourFormat: Boolean): String {
    val pattern = if (is24HourFormat) "HH:mm" else "h:mm a"
    return ZonedDateTime.now()
        .withHour(hourOfDay)
        .withMinute(minute)
        .format(DateTimeFormatter.ofPattern(pattern).withDecimalStyle(DecimalStyle.ofDefaultLocale()))
}
