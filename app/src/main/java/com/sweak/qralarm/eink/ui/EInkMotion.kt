package com.sweak.qralarm.eink.ui

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.WindowRecomposerFactory
import androidx.compose.ui.platform.WindowRecomposerPolicy
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer

/**
 * E-ink fork: every Compose animation in the app (screen changes, AnimatedVisibility, ripples,
 * progress spinners, scrolling flings) jumps straight to its end state. E-ink panels ghost and
 * lag on animation frames, and this works even when the system animation scales can't be changed.
 */
object EInkMotion {

    private object NoMotion : MotionDurationScale {
        override val scaleFactor: Float = 0f
    }

    @OptIn(InternalComposeUiApi::class)
    fun install() {
        WindowRecomposerPolicy.setFactory(
            WindowRecomposerFactory { windowRootView ->
                windowRootView.createLifecycleAwareWindowRecomposer(coroutineContext = NoMotion)
            }
        )
    }
}
