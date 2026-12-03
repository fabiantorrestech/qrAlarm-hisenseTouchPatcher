package com.sweak.qralarm.eink

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isTrue
import com.sweak.qralarm.eink.alarm.EInkAlarmOptions
import com.sweak.qralarm.eink.chain.ChainPlanner
import com.sweak.qralarm.eink.chain.ChainPlanner.Decision
import com.sweak.qralarm.eink.chain.ChainProgress
import org.junit.Test

class AlarmChainAndOptionsTest {

    private val now = 1_700_000_000_000L
    private val minute = 60_000L

    @Test
    fun `options survive an encode and decode round trip`() {
        val options = EInkAlarmOptions(
            isBeaconDisarmEnabled = false,
            isHeadphoneDisarmEnabled = true,
            isDoNotLeaveEnabled = true,
            isPowerOffGuardEnabled = true,
            isBlockVolumeDownEnabled = true,
            isKeepRingerOnEnabled = true,
            chainDelaysMinutes = listOf(3, 10)
        )
        assertThat(EInkAlarmOptions.decode(options.encode())).isEqualTo(options)
        assertThat(options.needsAccessibilityService).isTrue()
    }

    @Test
    fun `missing or broken options fall back to defaults`() {
        assertThat(EInkAlarmOptions.decode(null)).isEqualTo(EInkAlarmOptions())
        assertThat(EInkAlarmOptions.decode("")).isEqualTo(EInkAlarmOptions())
        assertThat(EInkAlarmOptions.decode("{not json")).isEqualTo(EInkAlarmOptions())
        assertThat(EInkAlarmOptions.decode("{}")).isEqualTo(EInkAlarmOptions())
        assertThat(EInkAlarmOptions().isBeaconDisarmEnabled).isTrue()
        assertThat(EInkAlarmOptions().needsAccessibilityService).isFalse()
    }

    @Test
    fun `unknown fields from a newer build are ignored`() {
        val decoded = EInkAlarmOptions.decode("""{"isHeadphoneDisarmEnabled":true,"futureThing":1}""")
        assertThat(decoded.isHeadphoneDisarmEnabled).isTrue()
    }

    @Test
    fun `no chain means finish`() {
        assertThat(ChainPlanner.onStopped(emptyList(), null, now)).isEqualTo(Decision.Finish)
    }

    @Test
    fun `chain rings each follow-up once then finishes`() {
        val delays = listOf(3, 10)

        val first = ChainPlanner.onStopped(delays, null, now) as Decision.RingAgain
        assertThat(first.ringAtMillis).isEqualTo(now + 3 * minute)
        assertThat(first.progress.nextIndex).isEqualTo(1)

        val later = now + 5 * minute
        val second = ChainPlanner.onStopped(delays, first.progress, later) as Decision.RingAgain
        assertThat(second.ringAtMillis).isEqualTo(later + 10 * minute)

        val end = ChainPlanner.onStopped(delays, second.progress, later + 12 * minute)
        assertThat(end).isEqualTo(Decision.Finish)
    }

    @Test
    fun `stale progress starts the chain over`() {
        val stale = ChainProgress(nextIndex = 2, updatedAtMillis = now - ChainPlanner.STALE_AFTER_MILLIS - 1)
        val decision = ChainPlanner.onStopped(listOf(5, 5), stale, now)
        assertThat(decision).isInstanceOf(Decision.RingAgain::class)
        assertThat((decision as Decision.RingAgain).progress.nextIndex).isEqualTo(1)
    }

    @Test
    fun `zero minute delay is raised to one minute`() {
        val decision = ChainPlanner.onStopped(listOf(0), null, now) as Decision.RingAgain
        assertThat(decision.ringAtMillis).isEqualTo(now + minute)
    }
}
