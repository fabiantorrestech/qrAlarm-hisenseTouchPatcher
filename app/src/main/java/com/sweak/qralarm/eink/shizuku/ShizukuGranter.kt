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
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import javax.inject.Inject
import javax.inject.Singleton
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

        return withTimeoutOrNull(120_000L) {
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

    /** Turns off Android's window/transition/animator animations (helps e-ink ghosting). */
    fun disableSystemAnimationsCommands(): List<String> = listOf(
        "settings put global window_animation_scale 0",
        "settings put global transition_animation_scale 0",
        "settings put global animator_duration_scale 0"
    )

    suspend fun runCommands(commands: List<String>): List<CommandResult> = mutex.withLock {
        val service = bindShellService()
            ?: return@withLock commands.map { CommandResult(it, -1, "Shizuku isn't ready") }

        withContext(Dispatchers.IO) {
            commands.map { command ->
                try {
                    val raw = service.exec(command)
                    val exitCode = raw.substringBefore('\n').trim().toIntOrNull() ?: -1
                    CommandResult(command, exitCode, raw.substringAfter('\n', ""))
                } catch (exception: Exception) {
                    shellService = null
                    CommandResult(command, -1, exception.message ?: "Remote call failed")
                }
            }
        }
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

        return withTimeoutOrNull(10_000L) {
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
    }
}
