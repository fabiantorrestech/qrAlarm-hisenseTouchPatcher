package com.sweak.qralarm.eink.diag

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import com.sweak.qralarm.core.domain.alarm.AlarmsRepository
import com.sweak.qralarm.eink.guard.AlarmGuard
import com.sweak.qralarm.eink.ringing.RingInProgressMarker
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * E-ink fork: diagnostics for testing over adb only (callers other than root and shell are
 * refused):
 *
 * - `adb shell content call --uri content://<appId>.diag --method silent_test --arg 120`
 *   silent test mode for 120 minutes (0 = off, at most 720).
 * - `adb shell content call --uri content://<appId>.diag --method dump`
 *   the event log plus the state of every alarm.
 *
 * Providers are created before Application.onCreate, so dependencies are fetched in [call].
 */
class DiagProvider : ContentProvider() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Dependencies {
        fun silentTestMode(): SilentTestMode
        fun alarmsRepository(): AlarmsRepository
        fun alarmGuard(): AlarmGuard
    }

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val callingUid = Binder.getCallingUid()
        if (callingUid != ROOT_UID && callingUid != SHELL_UID) {
            throw SecurityException("Diagnostics are for adb only (uid $callingUid)")
        }

        val context = context ?: return null
        val dependencies = EntryPointAccessors.fromApplication(
            context.applicationContext,
            Dependencies::class.java
        )

        // Work as this app, not as the shell that called:
        val identity = Binder.clearCallingIdentity()
        try {
            return when (method) {
                METHOD_SILENT_TEST -> silentTest(context, dependencies.silentTestMode(), arg)
                METHOD_DUMP -> Bundle().apply {
                    putString(
                        "text",
                        AlarmEventLog.read(context) + alarmStateLines(dependencies) +
                                "ringMarker=${RingInProgressMarker.read(context) ?: "-"}\n"
                    )
                }
                else -> throw IllegalArgumentException(
                    "Unknown method '$method' (use $METHOD_SILENT_TEST or $METHOD_DUMP)"
                )
            }
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    private fun silentTest(context: Context, silentTestMode: SilentTestMode, arg: String?): Bundle {
        val minutes = arg?.trim()?.toIntOrNull()
            ?: throw IllegalArgumentException("--arg must be the number of minutes (0 = off)")
        val until = silentTestMode.setSilentFor(minutes)
        AlarmEventLog.log(
            context,
            "SILENT_TEST_SET",
            "minutes=$minutes until=${DiagStorage.isoLocal(until)}"
        )
        return Bundle().apply {
            putLong("until", until)
            putString("until_text", if (until == 0L) "off" else DiagStorage.isoLocal(until))
        }
    }

    private fun alarmStateLines(dependencies: Dependencies): String = try {
        val alarms = runBlocking { dependencies.alarmsRepository().getAllAlarms().first() }
        val alarmGuard = dependencies.alarmGuard()
        val silentUntil = dependencies.silentTestMode().activeUntilMillis()

        buildString {
            append("\n--- alarms (${alarms.size}) ---\n")
            alarms.forEach { alarm ->
                append("id=${alarm.alarmId}")
                append(" label=${alarm.alarmLabel ?: "-"}")
                append(" enabled=${alarm.isAlarmEnabled}")
                append(" running=${alarm.isAlarmRunning}")
                append(" snoozed=${alarm.snoozeConfig.isAlarmSnoozed}")
                append(" nextAlarmTime=${DiagStorage.isoLocal(alarm.nextAlarmTimeInMillis)}")
                append(" snoozeTime=${DiagStorage.isoLocal(alarm.snoozeConfig.nextSnoozedAlarmTimeInMillis)}")
                append(" pendingIntentExists=${alarmGuard.isRegistered(alarm.alarmId)}")
                append('\n')
            }
            append("silentTestActive=${dependencies.silentTestMode().isActive()}")
            append(" silentUntil=${DiagStorage.isoLocal(silentUntil)}\n")
        }
    } catch (exception: Exception) {
        "\n--- alarms unavailable: $exception ---\n"
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        throw UnsupportedOperationException("Use call()")

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    private companion object {
        const val ROOT_UID = 0
        const val SHELL_UID = 2000 // android.os.Process.SHELL_UID
        const val METHOD_SILENT_TEST = "silent_test"
        const val METHOD_DUMP = "dump"
    }
}
