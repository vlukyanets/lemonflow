package io.github.vlukyanets.lemonflow.domain.plan

import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals

class PlanNudgeTest {

    private val berlin = ZoneId.of("Europe/Berlin")

    private fun at(text: String, zone: ZoneId = berlin) = ZonedDateTime.of(LocalDateTime.parse(text), zone).toInstant()

    @Test
    fun `later today when the time is still ahead, else tomorrow`() {
        val nine = LocalTime.of(21, 0)
        assertEquals(at("2026-12-07T21:00"), PlanNudge.nextAt(nine, at("2026-12-07T18:30"), berlin))
        assertEquals(at("2026-12-08T21:00"), PlanNudge.nextAt(nine, at("2026-12-07T21:00"), berlin))
        assertEquals(at("2026-12-08T21:00"), PlanNudge.nextAt(nine, at("2026-12-07T23:10"), berlin))
    }

    @Test
    fun `a time the spring jump skips comes right after the jump`() {
        // 2026-03-29: Berlin clocks go from 02:00 to 03:00.
        val next = PlanNudge.nextAt(LocalTime.of(2, 30), at("2026-03-29T01:00"), berlin)
        assertEquals(at("2026-03-29T03:30"), next)
    }

    @Test
    fun `a time the autumn fall-back repeats comes the first time`() {
        // 2026-10-25: Berlin clocks go from 03:00 back to 02:00; 02:30 happens twice.
        val first = ZonedDateTime.of(LocalDateTime.parse("2026-10-25T02:30"), berlin).withEarlierOffsetAtOverlap().toInstant()
        assertEquals(first, PlanNudge.nextAt(LocalTime.of(2, 30), at("2026-10-25T01:00"), berlin))
    }

    @Test
    fun `the zone's clock decides, not UTC's`() {
        val tokyo = ZoneId.of("Asia/Tokyo")
        // 21:00 in Tokyo is 12:00 UTC; at 13:00 UTC it has passed there.
        val now = at("2026-12-07T13:00", ZoneId.of("UTC"))
        assertEquals(at("2026-12-08T21:00", tokyo), PlanNudge.nextAt(LocalTime.of(21, 0), now, tokyo))
    }

    @Test
    fun `missing keeps the suggested items not on the plan, in order`() {
        val due = listOf("wake" to "Wake up", "gym" to "Gym", "read" to "Read")
        assertEquals(listOf("wake" to "Wake up", "read" to "Read"), PlanNudge.missing(due, setOf("gym")) { it.first })
        assertEquals(emptyList(), PlanNudge.missing(due, setOf("wake", "gym", "read")) { it.first })
    }

    @Test
    fun `summary names two and counts the rest`() {
        assertEquals(listOf("A", "B") to 3, PlanNudge.summary(listOf("A", "B", "C", "D", "E")))
        assertEquals(listOf("A") to 0, PlanNudge.summary(listOf("A")))
    }
}
