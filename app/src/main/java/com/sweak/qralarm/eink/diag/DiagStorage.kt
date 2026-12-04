package com.sweak.qralarm.eink.diag

import android.content.Context
import android.content.SharedPreferences
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * E-ink fork: storage shared by the diagnostics. Everything lives in device-protected storage, so
 * a process cold-started by an alarm before the first unlock (Direct Boot) can read and write it.
 */
internal object DiagStorage {
    private const val PREFS_NAME = "qralarm_diag"

    private val isoFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

    fun deviceProtectedContext(context: Context): Context =
        context.createDeviceProtectedStorageContext()

    fun prefs(context: Context): SharedPreferences =
        deviceProtectedContext(context).getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Local date and time, e.g. 2026-12-04T07:30:00, or "-" for null / 0. */
    fun isoLocal(millis: Long?): String {
        if (millis == null || millis == 0L) return "-"
        return Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(isoFormat)
    }
}
