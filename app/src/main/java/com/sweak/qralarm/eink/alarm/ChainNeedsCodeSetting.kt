package com.sweak.qralarm.eink.alarm

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.sweak.qralarm.R
import com.sweak.qralarm.core.designsystem.icon.QRAlarmIcons
import com.sweak.qralarm.core.designsystem.theme.space

/**
 * E-ink fork: the "Alarms chain" row while the alarm doesn't require a code to stop. AlarmChain
 * only re-rings alarms that need a code (each follow-up ring needs the same proof as the first),
 * so the row is shown greyed out and doesn't open the chain page. The stored follow-up delays are
 * left untouched, so turning the code back on brings the chain back as it was.
 */
@Composable
fun ChainNeedsCodeSetting(
    codeToggleTitle: String,
    chainedRings: Int,
    modifier: Modifier = Modifier
) {
    val dimmedColor = LocalContentColor.current.copy(alpha = DISABLED_ALPHA)

    Column(modifier = modifier.fillMaxWidth()) {
        HorizontalDivider(
            thickness = 1.dp,
            color = LocalContentColor.current,
            modifier = Modifier.padding(horizontal = MaterialTheme.space.medium)
        )

        Column(
            verticalArrangement = Arrangement.spacedBy(space = MaterialTheme.space.xSmall),
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) { disabled() }
                .padding(all = MaterialTheme.space.medium)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = QRAlarmIcons.Chain,
                    contentDescription = stringResource(R.string.content_description_chain_icon),
                    tint = dimmedColor,
                    modifier = Modifier
                        .padding(end = MaterialTheme.space.small)
                        .size(size = MaterialTheme.space.mediumLarge)
                )

                Text(
                    text = stringResource(R.string.alarms_chain),
                    style = MaterialTheme.typography.titleLarge,
                    color = dimmedColor
                )
            }

            // Full strength on purpose: this line is the reason the row is off, and a dimmed
            // grey is hard to read on the e-ink screen.
            Text(
                text = chainNeedsCodeDescription(codeToggleTitle, chainedRings),
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

private fun chainNeedsCodeDescription(codeToggleTitle: String, chainedRings: Int): String {
    val needsCode = "Off: needs \"$codeToggleTitle\""
    return when (chainedRings) {
        0 -> needsCode
        1 -> "$needsCode. Your 1 follow-up ring comes back when you turn it on."
        else -> "$needsCode. Your $chainedRings follow-up rings come back when you turn it on."
    }
}

/** Material's disabled-content alpha. */
private const val DISABLED_ALPHA = 0.38f
