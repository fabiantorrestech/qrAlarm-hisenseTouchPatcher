package com.sweak.qralarm.eink.ringing

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner

/**
 * E-ink fork: one ViewModelStore per alarm shown on the alarm screen, kept by the activity (it
 * survives configuration changes like the activity's own store).
 *
 * When another alarm takes the screen over (AlarmActivity.switchToAlarm), the old alarm's view
 * models (alarm screen, code entry, emergency task) are cleared with its store, so their
 * coroutines (state collection, the emergency task's countdowns, a dismiss in flight) stop instead
 * of running on until the activity dies, and the same alarm coming back gets fresh ones.
 */
class AlarmScreenViewModelStores : ViewModel() {
    private val stores = mutableMapOf<Long, ViewModelStore>()

    fun storeFor(alarmId: Long): ViewModelStore = stores.getOrPut(alarmId) { ViewModelStore() }

    fun clear(alarmId: Long) {
        stores.remove(alarmId)?.clear()
    }

    override fun onCleared() {
        stores.values.forEach { it.clear() }
        stores.clear()
    }
}

/**
 * Gives [content] (the alarm screen's nav entries take their view model stores from it) the store
 * of [alarmId], and clears that store when this alarm leaves the screen, except for a
 * configuration change, where the recreated activity picks the same store up again.
 */
@Composable
fun PerAlarmViewModelStore(
    alarmId: Long,
    stores: AlarmScreenViewModelStores,
    isChangingConfigurations: () -> Boolean,
    content: @Composable () -> Unit
) {
    val owner = remember(alarmId, stores) {
        object : ViewModelStoreOwner {
            override val viewModelStore: ViewModelStore = stores.storeFor(alarmId)
        }
    }
    DisposableEffect(alarmId, stores) {
        onDispose {
            if (!isChangingConfigurations()) stores.clear(alarmId)
        }
    }
    CompositionLocalProvider(LocalViewModelStoreOwner provides owner, content = content)
}
