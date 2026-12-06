package io.github.vlukyanets.lemonflow.domain.plan

import java.time.Duration
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * PLAN-12: an estimate learned from the past. When an item usually takes noticeably more or less
 * than its estimate, the time it usually takes is offered in place of it; nothing changes by itself.
 */
object Estimates {
    /** How many of the latest done days count. */
    const val SAMPLES = 5

    /** Fewer done days than this say too little. */
    const val MIN_SAMPLES = 3

    /** An offer is rounded to this many minutes. */
    const val STEP_MINUTES = 5

    /** The offer must differ from the estimate by this share of it... */
    private const val MIN_SHARE = 0.2

    /** ...and by at least this many minutes. */
    private const val MIN_DIFFERENCE_MINUTES = 5

    /**
     * The minutes to offer for an item, or null when there is nothing to say. [tracked] is the time
     * tracked on it on each day it was ticked done, latest first; a day with under a minute
     * tracked (ticked done without a timer) doesn't count. The offer is the median of the latest
     * [SAMPLES] counted days, rounded to [STEP_MINUTES]; it is made when there is no [current]
     * estimate, or when it differs from it by a fifth and by [MIN_DIFFERENCE_MINUTES] or more.
     */
    fun suggestedMinutes(current: Int?, tracked: List<Duration>): Int? {
        val recent = tracked.filter { it >= Duration.ofMinutes(1) }.take(SAMPLES)
        if (recent.size < MIN_SAMPLES) return null
        val seconds = recent.map { it.seconds }.sorted()
        val middle = seconds.size / 2
        val median = if (seconds.size % 2 == 1) seconds[middle].toDouble() else (seconds[middle - 1] + seconds[middle]) / 2.0
        val usual = median / 60.0
        val offer = max(STEP_MINUTES, (usual / STEP_MINUTES).roundToInt() * STEP_MINUTES)
        if (current == null) return offer
        // The real difference, not the rounded one: 24 min against 20 is not 5 apart.
        val threshold = max(MIN_DIFFERENCE_MINUTES.toDouble(), current * MIN_SHARE)
        return offer.takeIf { abs(usual - current) >= threshold && it != current }
    }
}
