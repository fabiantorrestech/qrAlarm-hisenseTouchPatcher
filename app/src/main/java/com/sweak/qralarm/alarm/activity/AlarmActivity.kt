package com.sweak.qralarm.alarm.activity

import android.app.KeyguardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.sweak.qralarm.alarm.navigation.AlarmNavContent
import com.sweak.qralarm.app.activity.MainActivity
import com.sweak.qralarm.core.designsystem.theme.QRAlarmTheme
import com.sweak.qralarm.core.domain.alarm.AlarmsRepository
import com.sweak.qralarm.core.domain.alarm.DismissAlarm
import com.sweak.qralarm.core.domain.alarm.StopAlarmRinging
import com.sweak.qralarm.core.domain.user.UserDataRepository
import com.sweak.qralarm.core.domain.user.model.Theme
import com.sweak.qralarm.core.navigation.Navigator
import com.sweak.qralarm.core.navigation.rememberNavigationState
import com.sweak.qralarm.core.navigation.routes.AlarmRoute
import com.sweak.qralarm.eink.DeviceProfile
import com.sweak.qralarm.eink.LocalDeviceHasCamera
import com.sweak.qralarm.eink.alarm.EInkAlarmOptions
import com.sweak.qralarm.eink.diag.AlarmEventLog
import com.sweak.qralarm.eink.diag.SilentTestFrame
import com.sweak.qralarm.eink.diag.SilentTestMode
import com.sweak.qralarm.eink.diag.silentTestBannerText
import com.sweak.qralarm.eink.disarm.HandsFreeDisarmRunner
import com.sweak.qralarm.eink.ringing.AlarmScreenViewModelStores
import com.sweak.qralarm.eink.ringing.EInkRingingGuard
import com.sweak.qralarm.eink.ringing.PerAlarmViewModelStore
import com.sweak.qralarm.sync.SyncCoordinator
import com.sweak.qralarm.eink.disarm.LocalHandsFreeHint
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds

@AndroidEntryPoint
class AlarmActivity : FragmentActivity() {

    @Inject
    lateinit var userDataRepository: UserDataRepository

    @Inject
    lateinit var stopAlarmRinging: StopAlarmRinging

    @Inject
    lateinit var alarmsRepository: AlarmsRepository

    @Inject
    lateinit var dismissAlarm: DismissAlarm

    @Inject
    lateinit var handsFreeDisarmRunner: HandsFreeDisarmRunner

    @Inject
    lateinit var syncCoordinator: SyncCoordinator

    @Inject
    lateinit var eInkRingingGuard: EInkRingingGuard

    // E-ink fork: the device's camera answer (per-device dismiss method):
    @Inject
    lateinit var deviceProfile: DeviceProfile

    // E-ink fork: silent test mode, for the "SILENT TEST" bar:
    @Inject
    lateinit var silentTestMode: SilentTestMode

    // E-ink fork: observable, so the screen can move to another alarm that takes over the ring:
    private var alarmId by mutableLongStateOf(0L)
    private var isLaunchedFromMainActivity: Boolean = false
    private var isAlarmFinishing: Boolean = false
    private var isRelaunch: Boolean = false
    private var handsFreeHint by mutableStateOf<String?>(null)
    private var silentTestBanner by mutableStateOf<String?>(null)
    private var stoppedElsewhereJob: Job? = null
    // E-ink fork: per-alarm view model stores, cleared when another alarm takes the screen over:
    private val alarmScreenViewModelStores: AlarmScreenViewModelStores by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge()

        showOverLockScreen()

        alarmId = intent.extras?.getLong(EXTRA_ALARM_ID) ?: 0
        isLaunchedFromMainActivity =
            intent.extras?.getBoolean(EXTRA_LAUNCHED_FROM_MAIN_ACTIVITY) == true
        isRelaunch = intent.extras?.getBoolean(EXTRA_IS_RELAUNCH) == true

        setContent {
            val theme by userDataRepository.theme.collectAsStateWithLifecycle(Theme.Default)
            val hasCamera by deviceProfile.hasCamera.collectAsStateWithLifecycle()

            QRAlarmTheme(theme = theme) {
              CompositionLocalProvider(
                  LocalHandsFreeHint provides handsFreeHint,
                  LocalDeviceHasCamera provides hasCamera
              ) {
               // E-ink fork: another alarm taking over this screen starts it afresh (switchToAlarm):
               key(alarmId) {
                // The alarm this content (and every callback below) belongs to:
                val screenAlarmId = alarmId
                PerAlarmViewModelStore(
                    alarmId = screenAlarmId,
                    stores = alarmScreenViewModelStores,
                    isChangingConfigurations = { isChangingConfigurations }
                ) {
                    val startRoute = AlarmRoute(idOfAlarm = screenAlarmId)
                    val navigationState = rememberNavigationState(
                        startRoute = startRoute,
                        topLevelRoutes = setOf(startRoute)
                    )
                    val navigator = remember { Navigator(navigationState) }

                    // E-ink fork: "SILENT TEST" bar while this ring is silent:
                    SilentTestFrame(bannerText = silentTestBanner) {
                    AlarmNavContent(
                        navigationState = navigationState,
                        navigator = navigator,
                        isTransient = !isLaunchedFromMainActivity,
                        onStopAlarm = { finishAlarm(screenAlarmId) },
                        onSnoozeAlarm = { finishSnoozedAlarm(screenAlarmId) },
                        onAlarmDisabledWithCode = { uriStringToTryToOpen ->
                            if (uriStringToTryToOpen == null) {
                                finishAlarm(
                                    screenAlarmId,
                                    onRingingStopped = {
                                        navigator.goBack()
                                        delay(ALARM_CONFIRMATION_DISPLAY_DURATION)
                                    }
                                )
                            } else {
                                finishAlarmAndOpenUri(
                                    finishingAlarmId = screenAlarmId,
                                    uriString = uriStringToTryToOpen,
                                    onUnlockCancelled = { navigator.goBack() }
                                )
                            }
                        },
                        onEmergencyTaskCompleted = { finishAlarm(screenAlarmId) }
                    )
                    }
                }
               }
              }
            }
        }

        observeHandsFreeDisarm()
        closeWhenStoppedElsewhere()
        observeSilentTest()
        followRingTakeover()
    }

    /**
     * E-ink fork: shows the silent test bar once this alarm's ring turned out silent, and keeps it
     * until the screen closes (also over the stop / snooze confirmation).
     */
    private fun observeSilentTest() {
        lifecycleScope.launch {
            silentTestMode.currentRing.collect { silence ->
                if (silence != null && silence.alarmId == alarmId) {
                    silentTestBanner = silentTestBannerText(silence)
                }
            }
        }
    }

    /** E-ink fork: this alarm's options while it rings, else null. */
    private fun ringingOptions(): EInkAlarmOptions? =
        eInkRingingGuard.ringingAlarm.value?.takeIf { it.alarmId == alarmId }?.options

    // E-ink fork: Block volume down / Keep ringer on.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val options = ringingOptions()
        if (options != null &&
            (options.isBlockVolumeDownEnabled || options.isKeepRingerOnEnabled) &&
            (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || event.keyCode == KeyEvent.KEYCODE_VOLUME_MUTE)
        ) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    // E-ink fork: Do not leave alarm. Android may hold the relaunch for a few seconds after Home;
    // the accessibility service (or "display over other apps") lets it through.
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (ringingOptions()?.isDoNotLeaveEnabled == true && !isAlarmFinishing) {
            window.decorView.postDelayed({
                if (ringingOptions()?.isDoNotLeaveEnabled == true && !isAlarmFinishing) {
                    try {
                        startActivity(
                            Intent(this, AlarmActivity::class.java).apply {
                                putExtra(EXTRA_ALARM_ID, alarmId)
                                putExtra(EXTRA_LAUNCHED_FROM_MAIN_ACTIVITY, isLaunchedFromMainActivity)
                                putExtra(EXTRA_IS_RELAUNCH, true)
                                addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                            }
                        )
                    } catch (_: Exception) {
                    }
                }
            }, 300)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // E-ink fork: another alarm's screen intent (it took over the ring) moves this screen to it:
        if (switchToAlarmOfIntent(intent)) return
        isRelaunch = isRelaunch && intent.extras?.getBoolean(EXTRA_IS_RELAUNCH) == true

        // E-ink fork: a bring-back leaves the extra out, so the screen keeps its own value:
        if (intent.hasExtra(EXTRA_LAUNCHED_FROM_MAIN_ACTIVITY)) {
            isLaunchedFromMainActivity =
                intent.extras?.getBoolean(EXTRA_LAUNCHED_FROM_MAIN_ACTIVITY) == true
        }
    }

    /** E-ink fork: true when [intent] is for another alarm, and the screen moved to it. */
    private fun switchToAlarmOfIntent(intent: Intent): Boolean {
        val newAlarmId = intent.extras?.getLong(EXTRA_ALARM_ID) ?: 0L
        if (newAlarmId == 0L || newAlarmId == alarmId) return false

        switchToAlarm(
            newAlarmId = newAlarmId,
            isRelaunch = intent.extras?.getBoolean(EXTRA_IS_RELAUNCH) == true,
            reason = "intent"
        )
        return true
    }

    /**
     * E-ink fork: AlarmService lets a newly delivered alarm take over from the one ringing (the old
     * ring just stops). The full-screen intent of the new one only reaches this screen when the
     * device is off or locked, so the screen also follows the ringing alarm itself. Without this,
     * Stop / Snooze, the Back guard and the bring-back checks all acted on the old alarm.
     */
    private fun followRingTakeover() {
        lifecycleScope.launch {
            eInkRingingGuard.ringingAlarm.collect { ringing ->
                // A screen already closing is left to close; the bring-back opens a fresh one.
                if (ringing != null && ringing.alarmId != alarmId && !isFinishing) {
                    switchToAlarm(
                        newAlarmId = ringing.alarmId,
                        isRelaunch = false,
                        reason = "ring_takeover"
                    )
                }
            }
        }
    }

    /**
     * E-ink fork: shows [newAlarmId] on this screen from scratch: its own nav stack and view model
     * (the content is keyed on [alarmId]), stop-elsewhere watch, hint and silent test bar. A stop
     * or snooze of the old alarm still in progress finishes its own work but leaves the screen open.
     * "Opened from the app" is the screen's own and stays as it is.
     */
    private fun switchToAlarm(
        newAlarmId: Long,
        isRelaunch: Boolean,
        reason: String
    ) {
        AlarmEventLog.log(this, "ALARM_SCREEN_SWITCHED") {
            "from=$alarmId to=$newAlarmId reason=$reason"
        }
        this.isRelaunch = isRelaunch
        isAlarmFinishing = false
        alarmId = newAlarmId
        // A configuration change recreates the screen from its intent: it must name the new alarm.
        setIntent(
            Intent(intent)
                .putExtra(EXTRA_ALARM_ID, newAlarmId)
                .putExtra(EXTRA_LAUNCHED_FROM_MAIN_ACTIVITY, isLaunchedFromMainActivity)
                .putExtra(EXTRA_IS_RELAUNCH, isRelaunch)
        )

        handsFreeHint = handsFreeDisarmRunner.hint.value?.takeIf { it.alarmId == newAlarmId }?.text
        silentTestBanner = silentTestMode.currentRing.value
            ?.takeIf { it.alarmId == newAlarmId }
            ?.let { silentTestBannerText(it) }

        stoppedElsewhereJob?.cancel()
        closeWhenStoppedElsewhere()
    }

    /**
     * E-ink fork: the beacon / earbuds listener runs in the ringing service (HandsFreeDisarmRunner),
     * so it works on every alarm screen. This only shows its hint and closes the screen after it
     * stopped the alarm.
     */
    private fun observeHandsFreeDisarm() {
        lifecycleScope.launch {
            handsFreeDisarmRunner.hint.collect { hint ->
                handsFreeHint = hint?.takeIf { it.alarmId == alarmId }?.text
            }
        }
        lifecycleScope.launch {
            // Stopped hands-free or from the other device: close at once.
            eInkRingingGuard.externalStops.collect { stoppedAlarmId ->
                if (stoppedAlarmId == alarmId && !isAlarmFinishing) closeScreen()
            }
        }
    }

    /**
     * E-ink fork: never leave a dead alarm screen behind. If the alarm stops ringing by any other
     * way than this screen's own buttons (hands-free, the other device, a relaunch that came too
     * late), the screen closes itself instead of getting stuck.
     */
    private fun closeWhenStoppedElsewhere() {
        stoppedElsewhereJob = lifecycleScope.launch {
            var hasSeenRinging = false
            alarmsRepository.getAlarmFlow(alarmId = alarmId)
                .map { it.isAlarmRunning to it.snoozeConfig.isAlarmSnoozed }
                .distinctUntilChanged()
                .collectLatest { (isRunning, isSnoozed) ->
                    if (isRunning) {
                        hasSeenRinging = true
                        isAlarmFinishing = false
                        return@collectLatest
                    }
                    if (!hasSeenRinging && !isRelaunch) return@collectLatest
                    // Lets this screen's own stop / snooze confirmations run first:
                    delay(STOPPED_ELSEWHERE_GRACE)
                    if (isAlarmFinishing || isFinishing) return@collectLatest
                    // Opened from the app on a snoozed alarm: upstream keeps showing it.
                    if (isSnoozed && isLaunchedFromMainActivity && !isRelaunch) return@collectLatest
                    closeScreen()
                }
        }
    }

    private fun closeScreen() {
        isAlarmFinishing = true
        finish()
        if (isLaunchedFromMainActivity) {
            startActivity(Intent(this, MainActivity::class.java))
        }
    }

    private fun finishAlarm(
        finishingAlarmId: Long, // E-ink fork: see isFinishForAnotherAlarm.
        openUri: Uri? = null,
        onRingingStopped: suspend () -> Unit = {}
    ) {
        if (isFinishForAnotherAlarm(finishingAlarmId)) return // E-ink fork.
        isAlarmFinishing = true
        // Clears "do not leave" at once, so it can't bring this screen back while it closes
        // (E-ink fork: only this alarm's, not those of an alarm that took over the ring):
        eInkRingingGuard.stopFor(finishingAlarmId)
        lifecycleScope.launch {
            stopAlarmRinging(alarmId = finishingAlarmId)
            onRingingStopped()
            // E-ink fork: another alarm took this screen over meanwhile; it stays open for that one:
            if (alarmId != finishingAlarmId) return@launch
            finish()

            val isUriOpened = openUri != null && tryOpenUri(openUri)

            if (!isUriOpened && isLaunchedFromMainActivity) {
                startActivity(Intent(this@AlarmActivity, MainActivity::class.java))
            }
        }
    }

    private fun finishAlarmAndOpenUri(
        finishingAlarmId: Long, // E-ink fork: see isFinishForAnotherAlarm.
        uriString: String,
        onUnlockCancelled: () -> Unit
    ) {
        val hasWebScheme = uriString.startsWith("http://") || uriString.startsWith("https://")
        val uri = (if (hasWebScheme) uriString else "http://$uriString").toUri()

        val keyguardManager = getSystemService(KEYGUARD_SERVICE) as KeyguardManager

        if (!keyguardManager.isKeyguardSecure || !keyguardManager.isDeviceLocked) {
            finishAlarm(finishingAlarmId, openUri = uri)
            return
        }

        keyguardManager.requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = finishAlarm(finishingAlarmId, openUri = uri)

                override fun onDismissCancelled() = onUnlockCancelled()
            }
        )
    }

    private fun tryOpenUri(uri: Uri): Boolean =
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
            true
        } catch (_: Exception) {
            false
        }

    // An activity launched from MainActivity stays open to show the snoozed alarm:
    private fun finishSnoozedAlarm(snoozingAlarmId: Long) { // E-ink fork: see isFinishForAnotherAlarm.
        if (isFinishForAnotherAlarm(snoozingAlarmId)) return // E-ink fork.
        syncCoordinator.onLocalSnoozed(snoozingAlarmId)
        isAlarmFinishing = true
        eInkRingingGuard.stopFor(snoozingAlarmId) // E-ink fork: only this alarm's guards.
        lifecycleScope.launch {
            stopAlarmRinging(alarmId = snoozingAlarmId)

            if (!isLaunchedFromMainActivity) {
                delay(ALARM_CONFIRMATION_DISPLAY_DURATION)
                // E-ink fork: another alarm took this screen over meanwhile; it stays open for that one:
                if (alarmId != snoozingAlarmId) return@launch
                finish()
            }
        }
    }

    /**
     * E-ink fork: a stop / snooze / dismiss from the content of an alarm that no longer owns this
     * screen (it switched to another alarm, and the old content hadn't recomposed away yet) must
     * not stop or close the alarm now shown.
     */
    private fun isFinishForAnotherAlarm(finishingAlarmId: Long): Boolean {
        if (finishingAlarmId == alarmId) return false
        AlarmEventLog.log(this, "RING_FINISH_IGNORED", "finishFor=$finishingAlarmId shown=$alarmId")
        return true
    }

    @Suppress("DEPRECATION")
    private fun showOverLockScreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            window.apply {
                addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
                addFlags(WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
            }
        }

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    companion object {
        const val EXTRA_ALARM_ID = "alarmId"
        const val EXTRA_LAUNCHED_FROM_MAIN_ACTIVITY = "launchedFromMainActivity"
        /** Set by the fork's "do not leave" / power-off guard when they bring the screen back. */
        const val EXTRA_IS_RELAUNCH = "isRelaunch"

        private val STOPPED_ELSEWHERE_GRACE = 4.seconds

        private val ALARM_CONFIRMATION_DISPLAY_DURATION = 3.seconds
    }
}
