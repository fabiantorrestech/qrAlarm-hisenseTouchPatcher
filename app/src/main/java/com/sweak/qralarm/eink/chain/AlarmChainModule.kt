package com.sweak.qralarm.eink.chain

import com.sweak.qralarm.core.domain.alarm.AlarmDismissListener
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

@Module
@InstallIn(SingletonComponent::class)
abstract class AlarmChainModule {

    @Binds
    @IntoSet
    abstract fun bindAlarmChain(alarmChain: AlarmChain): AlarmDismissListener
}
