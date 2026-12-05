package com.sweak.qralarm.features.add_edit_alarm.destinations.alarms_chain

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sweak.qralarm.R
import com.sweak.qralarm.core.designsystem.icon.QRAlarmIcons
import com.sweak.qralarm.core.designsystem.theme.space
import com.sweak.qralarm.eink.alarm.EInkAlarmOptions
import com.sweak.qralarm.features.add_edit_alarm.AlarmDraftHandle
import com.sweak.qralarm.features.add_edit_alarm.destinations.alarms_chain.components.AddNewChainedAlarmCard
import com.sweak.qralarm.features.add_edit_alarm.destinations.alarms_chain.components.OriginalAlarmCard

/**
 * E-ink fork: upstream only shows this as a QRAlarm Pro teaser. Here each follow-up ring is a
 * delay after the previous ring was stopped, stored in the alarm's EInkAlarmOptions.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AlarmsChainSettingsScreen(
    alarmDraftHandle: AlarmDraftHandle,
    onCancelClicked: () -> Unit
) {
    val draft by alarmDraftHandle.draft.collectAsStateWithLifecycle()
    val delays = draft.einkOptions.chainDelaysMinutes

    fun setDelays(newDelays: List<Int>) {
        alarmDraftHandle.updateDraft { current ->
            current.withEInkOptions { it.copy(chainDelaysMinutes = newDelays) }
        }
    }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.alarms_chain),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onCancelClicked) {
                        Icon(
                            imageVector = QRAlarmIcons.BackArrow,
                            contentDescription =
                                stringResource(R.string.content_description_back_arrow_icon)
                        )
                    }
                }
            )
        }
    ) { paddingValues ->
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.space.medium),
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(horizontal = MaterialTheme.space.medium)
        ) {
            item(key = "description") {
                Text(
                    text = "After you stop this alarm it rings again after each delay below, " +
                            "so going back to bed doesn't work. Each ring needs the same proof " +
                            "as the first (code sheet, beacon or earbuds). The emergency task " +
                            "ends the chain. The chain works only while the alarm requires a " +
                            "code to stop.",
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(top = MaterialTheme.space.medium)
                )
            }

            item(key = "original_alarm_card") {
                if (draft.alarmHourOfDay != null && draft.alarmMinute != null) {
                    OriginalAlarmCard(
                        alarmHourOfDay = draft.alarmHourOfDay!!,
                        alarmMinute = draft.alarmMinute!!
                    )
                }
            }

            itemsIndexed(delays, key = { index, _ -> "chained_$index" }) { index, delay ->
                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(MaterialTheme.space.medium)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "Ring again #${index + 1}: $delay min after stopping",
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = { setDelays(delays.filterIndexed { i, _ -> i != index }) }
                            ) { Text("Remove") }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(MaterialTheme.space.small)) {
                            EInkAlarmOptions.CHAIN_DELAY_CHOICES_MINUTES.forEach { choice ->
                                FilterChip(
                                    selected = choice == delay,
                                    onClick = {
                                        setDelays(delays.mapIndexed { i, d -> if (i == index) choice else d })
                                    },
                                    label = { Text("$choice min") }
                                )
                            }
                        }
                    }
                }
            }

            if (delays.size < EInkAlarmOptions.MAX_CHAINED_RINGS) {
                item(key = "add_new_chained_alarm_card") {
                    AddNewChainedAlarmCard(
                        onAddNewChainedAlarmClicked = { setDelays(delays + DEFAULT_DELAY_MINUTES) },
                        modifier = Modifier.padding(bottom = MaterialTheme.space.medium)
                    )
                }
            }
        }
    }
}

private const val DEFAULT_DELAY_MINUTES = 5
