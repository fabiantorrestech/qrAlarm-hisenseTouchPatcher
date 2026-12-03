package com.sweak.qralarm.alarm.activity

import android.app.KeyguardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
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
import com.sweak.qralarm.eink.alarm.EInkAlarmOptions
import com.sweak.qralarm.eink.disarm.HandsFreeDisarm
import com.sweak.qralarm.eink.ringing.EInkRingingGuard
import com.sweak.qralarm.eink.disarm.LocalHandsFreeHint
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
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
    lateinit var handsFreeDisarm: HandsFreeDisarm

    @Inject
    lateinit var eInkRingingGuard: EInkRingingGuard

    private var alarmId: Long = 0L
    private var isLaunchedFromMainActivity: Boolean = false
    private var isAlarmFinishing: Boolean = false
    private var handsFreeHint by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge()

        showOverLockScreen()

        alarmId = intent.extras?.getLong(EXTRA_ALARM_ID) ?: 0
        isLaunchedFromMainActivity =
            intent.extras?.getBoolean(EXTRA_LAUNCHED_FROM_MAIN_ACTIVITY) == true

        setContent {
            val theme by userDataRepository.theme.collectAsStateWithLifecycle(Theme.Default)

            QRAlarmTheme(theme = theme) {
              CompositionLocalProvider(LocalHandsFreeHint provides handsFreeHint) {
                val startRoute = AlarmRoute(idOfAlarm = alarmId)
                val navigationState = rememberNavigationState(
                    startRoute = startRoute,
                    topLevelRoutes = setOf(startRoute)
                )
                val navigator = remember { Navigator(navigationState) }

                AlarmNavContent(
                    navigationState = navigationState,
                    navigator = navigator,
                    isTransient = !isLaunchedFromMainActivity,
                    onStopAlarm = { finishAlarm() },
                    onSnoozeAlarm = ::finishSnoozedAlarm,
                    onAlarmDisabledWithCode = { uriStringToTryToOpen ->
                        if (uriStringToTryToOpen == null) {
                            finishAlarm(
                                onRingingStopped = {
                                    navigator.goBack()
                                    delay(ALARM_CONFIRMATION_DISPLAY_DURATION)
                                }
                            )
                        } else {
                            finishAlarmAndOpenUri(
                                uriString = uriStringToTryToOpen,
                                onUnlockCancelled = { navigator.goBack() }
                            )
                        }
                    },
                    onEmergencyTaskCompleted = { finishAlarm() }
                )
              }
            }
        }

        listenForHandsFreeDisarm()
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

        isLaunchedFromMainActivity =
            intent.extras?.getBoolean(EXTRA_LAUNCHED_FROM_MAIN_ACTIVITY) == true
    }

    /**
     * E-ink fork: while a code-protected alarm rings, holding the device on the paired beacon or
     * plugging in wired headphones stops it, without tapping Stop first.
     */
    private fun listenForHandsFreeDisarm() {
        lifecycleScope.launch {
            // Re-arms on every ring (including after a snooze) and stops listening as soon as the
            // alarm stops ringing for any other reason:
            alarmsRepository.getAlarmFlow(alarmId = alarmId)
                // The alarm's own options decide which hands-free methods count:
                .map { if (it.isAlarmRunning && it.isUsingCode) it.einkOptions else null }
                .distinctUntilChanged()
                .collectLatest { options ->
                    if (options == null) {
                        handsFreeHint = null
                        return@collectLatest
                    }

                    handsFreeHint = HandsFreeDisarm.hintFor(handsFreeDisarm.availableMethods(options))

                    try {
                        handsFreeDisarm.awaitDisarm(options)
                    } catch (exception: CancellationException) {
                        throw exception
                    } catch (_: Exception) {
                        return@collectLatest
                    }

                    val currentAlarm = alarmsRepository.getAlarm(alarmId = alarmId)
                    if (isAlarmFinishing || currentAlarm?.isAlarmRunning != true) {
                        return@collectLatest
                    }

                    dismissAlarm(alarmId = alarmId, reason = DismissAlarm.Reason.CodeScanned)
                    finishAlarm()
                }
        }
    }

    private fun finishAlarm(
        openUri: Uri? = null,
        onRingingStopped: suspend () -> Unit = {}
    ) {
        isAlarmFinishing = true
        lifecycleScope.launch {
            stopAlarmRinging(alarmId = alarmId)
            onRingingStopped()
            finish()

            val isUriOpened = openUri != null && tryOpenUri(openUri)

            if (!isUriOpened && isLaunchedFromMainActivity) {
                startActivity(Intent(this@AlarmActivity, MainActivity::class.java))
            }
        }
    }

    private fun finishAlarmAndOpenUri(uriString: String, onUnlockCancelled: () -> Unit) {
        val hasWebScheme = uriString.startsWith("http://") || uriString.startsWith("https://")
        val uri = (if (hasWebScheme) uriString else "http://$uriString").toUri()

        val keyguardManager = getSystemService(KEYGUARD_SERVICE) as KeyguardManager

        if (!keyguardManager.isKeyguardSecure || !keyguardManager.isDeviceLocked) {
            finishAlarm(openUri = uri)
            return
        }

        keyguardManager.requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = finishAlarm(openUri = uri)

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
    private fun finishSnoozedAlarm() {
        lifecycleScope.launch {
            stopAlarmRinging(alarmId = alarmId)

            if (!isLaunchedFromMainActivity) {
                delay(ALARM_CONFIRMATION_DISPLAY_DURATION)
                finish()
            }
        }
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

        private val ALARM_CONFIRMATION_DISPLAY_DURATION = 3.seconds
    }
}
