package io.github.vlukyanets.lemonflow.domain.plan

import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class EstimatesTest {

    private fun minutes(vararg values: Long) = values.map(Duration::ofMinutes)

    @Test
    fun `fewer than three done days say nothing`() {
        assertNull(Estimates.suggestedMinutes(30, minutes(60, 60)))
    }

    @Test
    fun `days ticked done without a timer do not count`() {
        assertNull(Estimates.suggestedMinutes(30, minutes(60, 0, 60, 0)))
        assertEquals(60, Estimates.suggestedMinutes(30, minutes(60, 0, 60, 0, 60)))
    }

    @Test
    fun `the offer is the median, rounded to five minutes`() {
        assertEquals(45, Estimates.suggestedMinutes(30, minutes(44, 120, 46)))
        assertEquals(45, Estimates.suggestedMinutes(30, minutes(40, 50, 10, 90)))
    }

    @Test
    fun `only the latest five days count`() {
        assertEquals(60, Estimates.suggestedMinutes(30, minutes(60, 60, 60, 10, 10, 10, 10)))
    }

    @Test
    fun `a small difference is not worth an offer`() {
        assertNull(Estimates.suggestedMinutes(60, minutes(65, 70, 65)))
        assertNull(Estimates.suggestedMinutes(20, minutes(24, 24, 24)))
        assertEquals(75, Estimates.suggestedMinutes(60, minutes(75, 75, 75)))
    }

    @Test
    fun `a short estimate needs at least five minutes of difference`() {
        assertNull(Estimates.suggestedMinutes(10, minutes(13, 13, 13)))
        assertEquals(15, Estimates.suggestedMinutes(10, minutes(15, 15, 15)))
    }

    @Test
    fun `less time than estimated is offered too`() {
        assertEquals(30, Estimates.suggestedMinutes(60, minutes(30, 28, 33)))
    }

    @Test
    fun `without an estimate any usual time is offered`() {
        assertEquals(25, Estimates.suggestedMinutes(null, minutes(25, 25, 25)))
    }

    @Test
    fun `the offer is never under five minutes`() {
        assertEquals(5, Estimates.suggestedMinutes(null, minutes(1, 2, 1)))
    }
}
