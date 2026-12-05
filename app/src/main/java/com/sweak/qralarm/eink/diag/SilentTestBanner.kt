package com.sweak.qralarm.eink.diag

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sweak.qralarm.BuildConfig
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * E-ink fork: banner text for a silent test ring. No end time: the twin build, or (release) a
 * ring kept silent because it continues a silent one (resumed, snoozed, chained).
 */
fun silentTestBannerText(silence: SilentTestMode.RingSilence): String {
    val untilMillis = silence.untilMillis
        ?: return if (BuildConfig.DEBUG) "SILENT TEST (twin build)" else "SILENT TEST (continued)"
    val time = Instant.ofEpochMilli(untilMillis).atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("HH:mm"))
    return "SILENT TEST until $time"
}

/**
 * E-ink fork: shows [bannerText] as a plain black-on-white bar above [content], or [content]
 * alone when it is null. The content keeps its place in the composition either way.
 */
@Composable
fun SilentTestFrame(bannerText: String?, content: @Composable () -> Unit) {
    Column(modifier = Modifier.fillMaxSize()) {
        if (bannerText != null) {
            Text(
                text = bannerText,
                color = Color.Black,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.White)
                    .statusBarsPadding()
                    .padding(vertical = 6.dp)
            )
            HorizontalDivider(thickness = 2.dp, color = Color.Black)
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .then(
                    if (bannerText != null) {
                        Modifier.consumeWindowInsets(WindowInsets.statusBars)
                    } else {
                        Modifier
                    }
                )
        ) {
            content()
        }
    }
}
