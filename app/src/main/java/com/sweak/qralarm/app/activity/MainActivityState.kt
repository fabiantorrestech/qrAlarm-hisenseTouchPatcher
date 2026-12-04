package com.sweak.qralarm.app.activity

import com.sweak.qralarm.core.domain.user.model.Theme

data class MainActivityState(
    val shouldShowSplashScreen: Boolean = true,
    val isIntroductionFinished: Boolean? = null,
    val theme: Theme = Theme.Default,
    val isWhatsNewDialogVisible: Boolean = false,
    /** E-ink fork: true while this device hasn't said whether it has a camera. */
    val isCameraQuestionVisible: Boolean = false,
    val hasCamera: Boolean = com.sweak.qralarm.eink.EInkFork.USES_CAMERA
)
