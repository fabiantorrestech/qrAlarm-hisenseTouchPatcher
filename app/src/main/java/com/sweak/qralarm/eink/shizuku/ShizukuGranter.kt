package com.sweak.qralarm.eink.shizuku

import android.Manifest
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.sweak.qralarm.BuildConfig
import com.sweak.qralarm.eink.accessibility.EInkAccessibilityService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.concurrent.thread
import kotlin.coroutines.resume

/**
 * Grants this app every permission and exemption it needs for reliable alarms, using Shizuku's
 * shell privileges. Falls back silently when Shizuku isn't installed, running or allowed.
 */
@Singleton
class ShizukuGranter @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    enum class Status { NotInstalled, NotRunning, PermissionNeeded, Ready }

    data class CommandResult(val command: String, val exitCode: Int, val output: String) {
        val isSuccess: Boolean get() = exitCode == 0
    }

    private val packageName = context.packageName
    private val mutex = Mutex()
    private var shellService: IShellService? = null

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(packageName, ShellUserService::class.java.name))
            .daemon(false)
            .processNameSuffix("shell")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder != null && binder.pingBinder()) {
                shellService = IShellService.Stub.asInterface(binder)
            }
            pendingConnection?.invoke(shellService)
            pendingConnection = null
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            shellService = null
        }
    }
    private var pendingConnection: ((IShellService?) -> Unit)? = null

    fun status(): Status {
        val isInstalled = try {
            context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }

        val isRunning = try {
            Shizuku.pingBinder() && !Shizuku.isPreV11()
        } catch (_: Throwable) {
            false
        }

        return when {
            !isRunning && !isInstalled -> Status.NotInstalled
            !isRunning -> Status.NotRunning
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED ->
                Status.PermissionNeeded
            else -> Status.Ready
        }
    }

    /** Shows Shizuku's own "allow this app" dialog. Returns true when allowed. */
    suspend fun requestPermission(): Boolean {
        if (status() == Status.Ready) return true
        if (status() != Status.PermissionNeeded) return false
        // Denied with "don't ask again": Shizuku shows nothing and never calls back.
        if (Shizuku.shouldShowRequestPermissionRationale()) return false

        return withTimeoutOrNull(PERMISSION_TIMEOUT_MILLIS) {
            suspendCancellableCoroutine { continuation ->
                val listener = object : Shizuku.OnRequestPermissionResultListener {
                    override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                        if (requestCode != PERMISSION_REQUEST_CODE) return
                        Shizuku.removeRequestPermissionResultListener(this)
                        if (continuation.isActive) {
                            continuation.resume(grantResult == PackageManager.PERMISSION_GRANTED)
                        }
                    }
                }
                Shizuku.addRequestPermissionResultListener(listener)
                continuation.invokeOnCancellation {
                    Shizuku.removeRequestPermissionResultListener(listener)
                }
                Shizuku.requestPermission(PERMISSION_REQUEST_CODE)
            }
        } ?: false
    }

    /** Commands that make alarms reliable on this device. Each one is safe to run repeatedly. */
    fun reliabilityCommands(): List<String> = buildList {
        val sdk = Build.VERSION.SDK_INT
        if (sdk >= Build.VERSION_CODES.TIRAMISU) {
            add("pm grant $packageName ${Manifest.permission.POST_NOTIFICATIONS}")
        }
        if (sdk >= Build.VERSION_CODES.S) {
            add("pm grant $packageName ${Manifest.permission.BLUETOOTH_SCAN}")
            // Phone <-> Touch sync over Bluetooth:
            add("pm grant $packageName ${Manifest.permission.BLUETOOTH_ADVERTISE}")
        }
        add("pm grant $packageName ${Manifest.permission.ACCESS_COARSE_LOCATION}")
        add("pm grant $packageName ${Manifest.permission.ACCESS_FINE_LOCATION}")
        if (sdk == Build.VERSION_CODES.S || sdk == Build.VERSION_CODES.S_V2) {
            add("appops set $packageName SCHEDULE_EXACT_ALARM allow")
        }
        if (sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            add("appops set $packageName USE_FULL_SCREEN_INTENT allow")
        }
        add("dumpsys deviceidle whitelist +$packageName")
        add("cmd appops set $packageName RUN_IN_BACKGROUND allow")
        if (sdk >= Build.VERSION_CODES.P) {
            add("cmd appops set $packageName RUN_ANY_IN_BACKGROUND allow")
            add("am set-standby-bucket $packageName active")
        }
    }

    /**
     * Access the per-alarm special settings use: Do Not Disturb access (Keep ringer on), "display
     * over other apps" and the accessibility service (Power-off guard, Do not leave alarm).
     */
    fun specialFeatureCommands(): List<String> {
        val component = EInkAccessibilityService.componentName(context).flattenToString()
        return listOf(
            "cmd notification allow_dnd $packageName",
            "appops set $packageName SYSTEM_ALERT_WINDOW allow",
            // Adds our service to the enabled list without removing anyone else's:
            "s=\$(settings get secure enabled_accessibility_services); c=$component; " +
                    "case \"\$s\" in *\"\$c\"*) ;; null|\"\") settings put secure " +
                    "enabled_accessibility_services \"\$c\" ;; *) settings put secure " +
                    "enabled_accessibility_services \"\$s:\$c\" ;; esac; " +
                    "settings put secure accessibility_enabled 1"
        )
    }

    /** Turns off Android's window/transition/animator animations (helps e-ink ghosting). */
    fun disableSystemAnimationsCommands(): List<String> = listOf(
        "settings put global window_animation_scale 0",
        "settings put global transition_animation_scale 0",
        "settings put global animator_duration_scale 0"
    )

    /**
     * Runs [commands] with shell privileges and reports each step through [onProgress], so the
     * UI never just sits on "Working…". Uses Shizuku's user service when it starts, and falls back
     * to Shizuku's remote process API when it doesn't.
     */
    suspend fun runCommands(
        commands: List<String>,
        onProgress: (String) -> Unit = {}
    ): List<CommandResult> = mutex.withLock {
        onProgress("Starting Shizuku shell…")
        val service = bindShellService()
        val runnerName = if (service != null) "shell service" else "remote process (fallback)"

        coroutineScope {
            commands.mapIndexed { index, command ->
                onProgress("Running ${index + 1}/${commands.size} via $runnerName:\n$command")
                // The remote call itself can't be cancelled, so it runs in its own job and we
                // stop waiting for it after the timeout:
                val call = async(Dispatchers.IO) {
                    if (service != null) execWithService(service, command)
                    else execWithRemoteProcess(command)
                }
                withTimeoutOrNull(COMMAND_TIMEOUT_MILLIS) { call.await() }
                    ?: CommandResult(command, -1, "Timed out after ${COMMAND_TIMEOUT_MILLIS / 1000} s")
            }
        }
    }

    private fun execWithService(service: IShellService, command: String): CommandResult = try {
        val raw = service.exec(command)
        val exitCode = raw.substringBefore('\n').trim().toIntOrNull() ?: -1
        CommandResult(command, exitCode, raw.substringAfter('\n', ""))
    } catch (exception: Exception) {
        shellService = null
        CommandResult(command, -1, "Shell service call failed: ${exception.message}")
    }

    /** Shizuku's `newProcess` is private in API 13 but still there; many apps call it this way. */
    private fun execWithRemoteProcess(command: String): CommandResult = try {
        val newProcess = Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java
        ).apply { isAccessible = true }
        val process = newProcess.invoke(null, arrayOf("sh", "-c", "$command 2>&1"), null, null)
                as ShizukuRemoteProcess

        val output = StringBuilder()
        val reader = thread(isDaemon = true) {
            try {
                val text = process.inputStream.bufferedReader().use { it.readText() }
                synchronized(output) { output.append(text) }
            } catch (_: Exception) {
            }
        }
        val finished = process.waitForTimeout(COMMAND_TIMEOUT_MILLIS - 1_000, TimeUnit.MILLISECONDS)
        if (!finished) process.destroy()
        reader.join(1_000)
        val text = synchronized(output) { output.toString().trim() }
        CommandResult(command, if (finished) process.exitValue() else -1, text)
    } catch (throwable: Throwable) {
        val cause = (throwable as? java.lang.reflect.InvocationTargetException)?.targetException
            ?: throwable
        CommandResult(command, -1, "Remote process failed: ${cause.javaClass.simpleName}: ${cause.message}")
    }

    /** One line describing Shizuku's state, for the setup screen and bug reports. */
    fun diagnostics(): String = try {
        val isInstalled = try {
            context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
        if (!Shizuku.pingBinder()) {
            "Shizuku app ${if (isInstalled) "installed" else "not found"}; no binder received yet"
        } else {
            val uid = Shizuku.getUid()
            val mode = when (uid) {
                0 -> "root"
                2000 -> "adb"
                else -> "uid $uid"
            }
            val permission = when {
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> "allowed"
                Shizuku.shouldShowRequestPermissionRationale() -> "denied (allow it in the Shizuku app)"
                else -> "not asked yet"
            }
            "Shizuku v${Shizuku.getVersion()} ($mode), this app: $permission, " +
                    "shell service: ${if (shellService != null) "connected" else "not started"}"
        }
    } catch (throwable: Throwable) {
        "Shizuku check failed: ${throwable.javaClass.simpleName}: ${throwable.message}"
    }

    /** True when something the alarms need is missing, i.e. re-applying would help. */
    fun isAnythingMissing(): Boolean {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager

        val notificationsMissing = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !isGranted(Manifest.permission.POST_NOTIFICATIONS)
        val bluetoothMissing = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                !isGranted(Manifest.permission.BLUETOOTH_SCAN)) ||
                !isGranted(Manifest.permission.ACCESS_FINE_LOCATION)
        val batteryMissing = !powerManager.isIgnoringBatteryOptimizations(packageName)
        val backgroundRestricted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                activityManager.isBackgroundRestricted

        return notificationsMissing || bluetoothMissing || batteryMissing || backgroundRestricted
    }

    /** Re-applies the grants without any UI, only if Shizuku is already allowed. */
    suspend fun reapplyQuietlyIfNeeded(): List<CommandResult>? {
        if (!isAnythingMissing()) return null
        awaitBinder()
        if (status() != Status.Ready) return null
        return runCommands(reliabilityCommands())
    }

    /** Shizuku hands its binder to this process asynchronously, shortly after start-up. */
    private suspend fun awaitBinder() {
        if (Shizuku.pingBinder()) return
        withTimeoutOrNull(5_000L) {
            suspendCancellableCoroutine { continuation ->
                val listener = object : Shizuku.OnBinderReceivedListener {
                    override fun onBinderReceived() {
                        Shizuku.removeBinderReceivedListener(this)
                        if (continuation.isActive) continuation.resume(Unit)
                    }
                }
                continuation.invokeOnCancellation {
                    Shizuku.removeBinderReceivedListener(listener)
                }
                Shizuku.addBinderReceivedListenerSticky(listener)
            }
        }
    }

    private fun isGranted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private suspend fun bindShellService(): IShellService? {
        shellService?.let { if (it.asBinder().pingBinder()) return it }
        if (status() != Status.Ready) return null

        return withTimeoutOrNull(BIND_TIMEOUT_MILLIS) {
            suspendCancellableCoroutine { continuation ->
                pendingConnection = { service ->
                    if (continuation.isActive) continuation.resume(service)
                }
                continuation.invokeOnCancellation { pendingConnection = null }
                try {
                    Shizuku.bindUserService(userServiceArgs, serviceConnection)
                } catch (_: Throwable) {
                    pendingConnection = null
                    if (continuation.isActive) continuation.resume(null)
                }
            }
        }
    }

    companion object {
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        private const val PERMISSION_REQUEST_CODE = 4217
        private const val PERMISSION_TIMEOUT_MILLIS = 30_000L
        private const val BIND_TIMEOUT_MILLIS = 8_000L
        private const val COMMAND_TIMEOUT_MILLIS = 16_000L
    }
}
