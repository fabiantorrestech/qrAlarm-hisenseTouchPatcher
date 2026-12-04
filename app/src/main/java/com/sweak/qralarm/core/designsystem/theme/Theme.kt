package com.sweak.qralarm.core.designsystem.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.sweak.qralarm.core.domain.user.model.Theme

private val QRAlarmTheme = darkColorScheme(
    primary = ButterflyBush,
    onPrimary = Color.White,
    surface = Jacarta,
    onSurface = Color.White,
    onSurfaceVariant = Nobel,
    background = BlueZodiac,
    onBackground = Color.White,
    surfaceContainerLow = ButterflyBush,
    surfaceContainerHighest = ButterflyBush,
    error = Monza,
    onError = Color.White
)

/**
 * E-ink fork: pure black on white. No gradients, tonal surfaces or greys that dither into mush on
 * an e-paper panel. Screens branch on [isQRAlarmTheme] for the purple gradient look, so this
 * scheme is used with that flag off and every screen falls back to plain Material surfaces.
 */
private val EInkColorScheme = lightColorScheme(
    primary = Color.Black,
    onPrimary = Color.White,
    primaryContainer = Color.White,
    onPrimaryContainer = Color.Black,
    secondary = Color.Black,
    onSecondary = Color.White,
    secondaryContainer = Color.White,
    onSecondaryContainer = Color.Black,
    tertiary = Color.Black,
    onTertiary = Color.White,
    tertiaryContainer = Color.White,
    onTertiaryContainer = Color.Black,
    background = Color.White,
    onBackground = Color.Black,
    surface = Color.White,
    onSurface = Color.Black,
    surfaceVariant = Color.White,
    onSurfaceVariant = Color.Black,
    surfaceTint = Color.White,
    inverseSurface = Color.Black,
    inverseOnSurface = Color.White,
    inversePrimary = Color.White,
    outline = Color.Black,
    outlineVariant = Color.Black,
    scrim = Color.Black,
    surfaceBright = Color.White,
    surfaceDim = Color.White,
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainerLowest = Color.White,
    error = Color.Black,
    onError = Color.White,
    errorContainer = Color.White,
    onErrorContainer = Color.Black
)

/** The e-ink build always renders the e-ink scheme; the stored theme choice is ignored. */
val IS_EINK_THEME_FORCED: Boolean = com.sweak.qralarm.BuildConfig.IS_EINK_DEVICE

val LocalIsQRAlarmTheme = compositionLocalOf { false }

val MaterialTheme.isQRAlarmTheme: Boolean
    @Composable
    @ReadOnlyComposable
    get() = LocalIsQRAlarmTheme.current

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QRAlarmTheme(
    theme: Theme = Theme.Default,
    content: @Composable () -> Unit
) {
    val isUsingQRAlarmTheme = !IS_EINK_THEME_FORCED && theme is Theme.Default

    CompositionLocalProvider(
        LocalSpace provides Space(),
        LocalIsQRAlarmTheme provides isUsingQRAlarmTheme
    ) {
        val colorScheme =
            if (IS_EINK_THEME_FORCED) {
                EInkColorScheme
            } else if (theme is Theme.Dynamic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val darkTheme = isSystemInDarkTheme()
                val context = LocalContext.current
                if (darkTheme) {
                    dynamicDarkColorScheme(context)
                } else {
                    dynamicLightColorScheme(context)
                }
            } else QRAlarmTheme

        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography
        ) {
            if (IS_EINK_THEME_FORCED) {
                // E-ink fork: no ripple effects; they smear on e-ink panels.
                CompositionLocalProvider(LocalRippleConfiguration provides null, content = content)
            } else {
                content()
            }
        }
    }
}