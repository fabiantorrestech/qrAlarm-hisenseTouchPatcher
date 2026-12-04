package com.sweak.qralarm.eink.guard

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * E-ink fork: one app-wide lock around "read an alarm, then (re)arm or cancel it".
 *
 * Held by AlarmReconciler for each alarm it reconciles, and by the leaf use cases that write an
 * alarm and arm/cancel it (SetAlarm, SnoozeAlarm, DisableAlarm, DeleteAlarm, AlarmChain). That way
 * the reconciler can never re-arm a time it read before a concurrent edit, disable or delete.
 *
 * Re-entrant within one coroutine: a coroutine already holding the lock (marked by a context
 * element, which survives withContext) runs nested sections directly instead of waiting on
 * itself. That's what lets AlarmReconciler hold the lock while it hands a missed alarm to
 * RescheduleAlarms, which goes through SetAlarm/DisableAlarm. Don't `launch` new coroutines from
 * inside a locked section: they would inherit the marker and skip the lock after it is released.
 */
@Singleton
class AlarmScheduleLock @Inject constructor() {
    private val mutex = Mutex()

    suspend fun <T> withLock(block: suspend () -> T): T {
        if (currentCoroutineContext()[Holder]?.lock === this) return block()

        return mutex.withLock {
            withContext(Holder(this)) { block() }
        }
    }

    private class Holder(val lock: AlarmScheduleLock) : AbstractCoroutineContextElement(Holder) {
        companion object Key : CoroutineContext.Key<Holder>
    }
}
