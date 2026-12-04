package com.sweak.qralarm.sync

import com.sweak.qralarm.core.domain.alarm.AlarmDismissListener
import com.sweak.qralarm.core.domain.alarm.DismissAlarm
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Inject

/** Tells the other device when a ring here was stopped. */
class SyncDismissListener @Inject constructor(
    private val coordinator: SyncCoordinator
) : AlarmDismissListener {
    override suspend fun onAlarmDismissed(alarmId: Long, reason: DismissAlarm.Reason) {
        coordinator.onLocalDismissed(alarmId, reason)
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class SyncModule {
    @Binds
    @IntoSet
    abstract fun bindSyncDismissListener(listener: SyncDismissListener): AlarmDismissListener
}
