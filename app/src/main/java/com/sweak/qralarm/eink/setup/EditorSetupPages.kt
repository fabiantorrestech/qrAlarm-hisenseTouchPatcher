package com.sweak.qralarm.eink.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.sweak.qralarm.R
import com.sweak.qralarm.core.designsystem.icon.QRAlarmIcons

/*
 * Pages opened from the alarm editor's "Ways to stop this alarm", so a sheet can be made or a
 * beacon paired without leaving the alarm. Each page has its own CodeSheetBeaconViewModel (not
 * shared with the editor), so leaving the page also stops any beacon scan it started. The alarm
 * draft lives in the editor's entry, which stays on the back stack underneath.
 */

@Composable
fun EInkCodeSheetScreen(onBackClicked: () -> Unit) {
    val viewModel = hiltViewModel<CodeSheetBeaconViewModel>()
    EditorSetupPage(title = "Code sheet", onBackClicked = onBackClicked) {
        CodeSheetCard(viewModel = viewModel, title = "Printed code sheet")
    }
}

@Composable
fun EInkBeaconScreen(onBackClicked: () -> Unit) {
    val viewModel = hiltViewModel<CodeSheetBeaconViewModel>()
    EditorSetupPage(title = "Beacon", onBackClicked = onBackClicked) {
        BeaconCard(viewModel = viewModel, title = "BLE beacon (hands-free)")
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditorSetupPage(
    title: String,
    onBackClicked: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text(text = title, style = MaterialTheme.typography.titleLarge) },
                navigationIcon = {
                    IconButton(onClick = onBackClicked) {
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
        Column(
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            content = content
        )
    }
}
