package io.github.vlukyanets.lemonflow.domain.plan

import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TimeWindowTest {

    private fun t(text: String) = LocalTime.parse(text)

    @Test
    fun `a window's minutes run from its from time to its to time`() {
        assertEquals(60, TimeWindow.minutes(t("14:00"), t("15:00")))
        assertEquals(5, TimeWindow.minutes(t("09:55"), t("10:00")))
    }

    @Test
    fun `a to time earlier on the clock is after midnight`() {
        assertEquals(90, TimeWindow.minutes(t("23:00"), t("00:30")))
        assertEquals(23 * 60 + 59, TimeWindow.minutes(t("00:01"), t("00:00")))
    }

    @Test
    fun `the same minute twice is no window`() {
        assertNull(TimeWindow.minutes(t("10:00"), t("10:00")))
    }

    @Test
    fun `turning to on places it after the item's minutes`() {
        assertEquals(t("15:30"), TimeWindow.endAfter(t("14:45"), 45))
        assertEquals(t("00:15"), TimeWindow.endAfter(t("23:45"), 30))
    }
}
