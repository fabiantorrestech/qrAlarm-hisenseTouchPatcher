package com.sweak.qralarm.eink.diag

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * E-ink fork: a black-box log of what the alarm machinery did, readable with the diag provider's
 * `dump` method. One line per event: `yyyy-MM-dd HH:mm:ss.SSS | pid | event | details`.
 *
 * Lives in device-protected storage (`files/diag/events.log`), keeps at most ~256 KB and is
 * mirrored to logcat (tag `QRAlarmDiag`). Never throws: logging must not break an alarm.
 *
 * File I/O runs on a single background thread, never on the caller's (often main) thread; the
 * logcat mirror is immediate. [read] waits for queued writes so a dump includes every event.
 */
object AlarmEventLog {
    private const val TAG = "QRAlarmDiag"
    private const val MAX_BYTES = 256 * 1024L
    private const val KEY_LAST_EXIT_REASON_MILLIS = "lastLoggedExitReasonMillis"
    private const val MAX_EXIT_REASONS = 5

    private val lock = Any()
    private val writer = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "QRAlarmDiagLog").apply { isDaemon = true }
    }
    private val timeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")

    fun log(context: Context, event: String, details: String = "") {
        log(context, event) { details }
    }

    /**
     * Like [log], but [details] is built inside the log's own try/catch: use it whenever building
     * the details could throw, so a diagnostics bug never reaches the alarm code calling it.
     */
    fun log(context: Context, event: String, details: () -> String) {
        try {
            val singleLineDetails = details().replace('\n', ' ').replace('\r', ' ')
            val line = "${LocalDateTime.now().format(timeFormat)} | ${Process.myPid()} | " +
                    "$event | $singleLineDetails"

            try {
                Log.i(TAG, line)
            } catch (_: Throwable) { /* logcat unavailable, e.g. in unit tests */
            }

            writer.execute {
                try {
                    appendLine(context, line)
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun appendLine(context: Context, line: String) {
        synchronized(lock) {
            val file = logFile(context)
            file.parentFile?.mkdirs()
            FileOutputStream(file, true).use { output ->
                output.write("$line\n".toByteArray(Charsets.UTF_8))
                output.flush()
            }
            if (file.length() > MAX_BYTES) keepNewestHalf(file)
        }
    }

    /** The whole log, or a note why it couldn't be read. */
    fun read(context: Context): String = try {
        // Queued behind pending writes, so the dump includes every event logged before the call.
        writer.submit(Callable {
            synchronized(lock) {
                val file = logFile(context)
                if (file.exists()) file.readText(Charsets.UTF_8) else "(no events logged yet)\n"
            }
        }).get(5, TimeUnit.SECONDS)
    } catch (exception: Exception) {
        "(event log unreadable: $exception)\n"
    }

    /**
     * Logs PROCESS_START plus why earlier processes ended (Android 11+), only the exits that
     * weren't logged before.
     */
    fun logProcessStart(context: Context) {
        log(context, "PROCESS_START", "sdk=${Build.VERSION.SDK_INT}")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return

        // The exit-reason lookup is a binder call: keep it off the main thread (Application.onCreate).
        try {
            writer.execute { logEarlierProcessExits(context) }
        } catch (_: Throwable) {
        }
    }

    private fun logEarlierProcessExits(context: Context) {
        try {
            val prefs = DiagStorage.prefs(context)
            val lastLoggedMillis = prefs.getLong(KEY_LAST_EXIT_REASON_MILLIS, 0L)
            val activityManager = context.getSystemService(ActivityManager::class.java) ?: return
            val newExits = activityManager
                .getHistoricalProcessExitReasons(context.packageName, 0, MAX_EXIT_REASONS)
                .filter { it.timestamp > lastLoggedMillis }
                .sortedBy { it.timestamp }

            newExits.forEach { exit ->
                log(
                    context,
                    "PROCESS_EXIT",
                    "reason=${exitReasonName(exit.reason)} status=${exit.status} " +
                            "importance=${exit.importance} time=${DiagStorage.isoLocal(exit.timestamp)} " +
                            "description=${exit.description ?: "-"}"
                )
            }
            newExits.lastOrNull()?.let {
                prefs.edit().putLong(KEY_LAST_EXIT_REASON_MILLIS, it.timestamp).apply()
            }
        } catch (exception: Throwable) {
            log(context, "PROCESS_EXIT", "unavailable: $exception")
        }
    }

    private fun logFile(context: Context): File =
        File(File(DiagStorage.deviceProtectedContext(context).filesDir, "diag"), "events.log")

    private fun keepNewestHalf(file: File) {
        val bytes = file.readBytes()
        var start = bytes.size / 2
        // Start at a line boundary:
        while (start < bytes.size && bytes[start] != '\n'.code.toByte()) start++
        val kept = if (start < bytes.size) bytes.copyOfRange(start + 1, bytes.size) else ByteArray(0)

        val temporary = File(file.parentFile, "${file.name}.tmp")
        temporary.writeBytes(kept)
        if (!temporary.renameTo(file)) {
            file.writeBytes(kept)
            temporary.delete()
        }
    }

    private fun exitReasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_UNKNOWN -> "UNKNOWN"
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        // Added after Android 11; the numbers are stable platform constants:
        14 -> "FREEZER"
        15 -> "PACKAGE_STATE_CHANGE"
        16 -> "PACKAGE_UPDATED"
        else -> "REASON_$reason"
    }
}
