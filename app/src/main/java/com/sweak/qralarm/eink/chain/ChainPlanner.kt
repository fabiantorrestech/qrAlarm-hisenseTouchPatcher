package com.sweak.qralarm.eink.chain

import kotlinx.serialization.Serializable

/** How far an alarm's chain has got: [nextIndex] is the follow-up ring to schedule next. */
@Serializable
data class ChainProgress(val nextIndex: Int, val updatedAtMillis: Long)

/** Pure decision logic for the alarms chain, so it can be unit-tested without Android. */
object ChainPlanner {

    /** A chain left half-done (alarm disabled, phone off) is forgotten after this long. */
    const val STALE_AFTER_MILLIS = 3 * 60 * 60 * 1000L

    sealed interface Decision {
        /** Ring again at [ringAtMillis], then remember [progress]. */
        data class RingAgain(val ringAtMillis: Long, val progress: ChainProgress) : Decision
        /** The chain is over (or there is none): forget the progress. */
        data object Finish : Decision
    }

    /**
     * Called when a ringing alarm was properly stopped (code, beacon, earbuds or the plain stop
     * button). Emergency dismissals and dismissals before the alarm fired never chain.
     */
    fun onStopped(
        delaysMinutes: List<Int>,
        progress: ChainProgress?,
        nowMillis: Long
    ): Decision {
        if (delaysMinutes.isEmpty()) return Decision.Finish

        val index = progress
            ?.takeIf { nowMillis - it.updatedAtMillis in 0..STALE_AFTER_MILLIS }
            ?.nextIndex
            ?: 0

        if (index !in delaysMinutes.indices) return Decision.Finish

        val ringAt = nowMillis + delaysMinutes[index].coerceAtLeast(1) * 60_000L
        return Decision.RingAgain(
            ringAtMillis = ringAt,
            progress = ChainProgress(nextIndex = index + 1, updatedAtMillis = nowMillis)
        )
    }
}
