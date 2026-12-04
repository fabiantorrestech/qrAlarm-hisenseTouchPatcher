package com.sweak.qralarm.eink.onboarding

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.sweak.qralarm.R
import com.sweak.qralarm.eink.EInkFork
import com.sweak.qralarm.eink.LocalDeviceHasCamera
import com.sweak.qralarm.features.onboarding.social_proof.model.Review
import com.sweak.qralarm.features.onboarding.social_proof.model.onboardingReviews

/**
 * E-ink fork: the first-run onboarding on the e-ink build and on devices without a camera.
 *
 * Looks (e-ink build only, decided by [EInkFork.IS_EINK_DEVICE]): upstream draws a purple gradient
 * and gold / purple accents that turn into dark grey mush behind black text on a greyscale panel,
 * so the e-ink build gets the theme's plain white page, black accents and outlined cards.
 *
 * Motion (e-ink build only): the reviews carousel never advances by itself. With animations off
 * ([com.sweak.qralarm.eink.ui.EInkMotion]) its timer finished instantly, so it flipped pages
 * nonstop and the screen never went idle. It can still be swiped by hand.
 *
 * Copy (no camera, decided by [LocalDeviceHasCamera]): upstream explains scanning a QR code. Without
 * a camera the alarm is stopped with the code sheet, a beacon or wired earbuds instead.
 *
 * The phone build with a camera gets exactly the upstream values from every function here.
 */
object EInkOnboarding {

    private val isEInk: Boolean get() = EInkFork.IS_EINK_DEVICE

    /** Upstream's page gradient, or nothing on e-ink (the Scaffold's white background shows). */
    fun pageBackground(upstream: Brush): Modifier =
        if (isEInk) Modifier else Modifier.background(brush = upstream)

    /** Upstream's accent colour (gold), or the current content colour (black) on e-ink. */
    @Composable
    fun accentColor(upstream: Color): Color =
        if (isEInk) LocalContentColor.current else upstream

    /** Upstream's filled background, or a white fill with a black outline on e-ink. */
    @Composable
    fun filledBackground(upstream: Color, shape: Shape): Modifier =
        if (isEInk) {
            Modifier
                .background(MaterialTheme.colorScheme.surface, shape)
                .border(1.dp, LocalContentColor.current, shape)
        } else {
            Modifier.background(upstream)
        }

    /** No border upstream; on e-ink a black outline, since white cards sit on a white page. */
    @Composable
    fun cardBorder(): BorderStroke? =
        if (isEInk) BorderStroke(2.dp, MaterialTheme.colorScheme.onSurface) else null

    /** Draws the gold review stars in black on e-ink; upstream draws them as they are. */
    @Composable
    fun imageTint(): ColorFilter? =
        if (isEInk) ColorFilter.tint(LocalContentColor.current) else null

    /** Whether the reviews carousel advances by itself (and shows its countdown ring). */
    val autoAdvanceReviews: Boolean get() = !isEInk

    /**
     * The reviews to show. Without a camera, only the ones that don't describe scanning a code:
     * the quotes are real, so they are left out rather than reworded.
     */
    @Composable
    fun reviews(): List<Review> =
        if (LocalDeviceHasCamera.current) onboardingReviews
        else onboardingReviews.filter { it.contentResourceId in reviewsWithoutScanning }
            .ifEmpty { onboardingReviews } // never empty: the carousel divides by its size

    private val reviewsWithoutScanning = setOf(R.string.review_2, R.string.review_5)

    /**
     * An onboarding string: upstream's text, or without a camera the fork's wording for the
     * strings that talk about QR codes. Every other string is upstream's on every device.
     */
    @Composable
    fun text(@StringRes resId: Int): String {
        val upstream = stringResource(resId)
        if (LocalDeviceHasCamera.current) return upstream
        return noCameraText(resId) ?: upstream
    }

    private fun noCameraText(@StringRes resId: Int): String? = when (resId) {
        R.string.how_it_works_subtitle ->
            "Keep what stops the alarm somewhere you actually need to be in the morning, " +
                "e.g. another room. The alarm only stops when you get there — so you're already up."
        R.string.how_it_works_step_2_title -> "Choose how it stops"
        R.string.how_it_works_step_2_description ->
            "The printed code sheet, a Bluetooth (BLE) beacon or wired earbuds. Set them up in " +
                "${if (isEInk) "Menu → E-ink device setup" else "Menu → Device setup"}, " +
                "or from the alarm editor."
        R.string.how_it_works_step_3_title -> "Get up to stop it"
        R.string.how_it_works_step_3_description ->
            "Walk over and type the code the alarm asks for, hold the device to the beacon " +
                "or plug in the earbuds. You're vertical."
        else -> null
    }
}

