package io.github.vlukyanets.lemonflow.domain.day

import io.github.vlukyanets.lemonflow.domain.at
import io.github.vlukyanets.lemonflow.domain.entryId
import io.github.vlukyanets.lemonflow.domain.min
import io.github.vlukyanets.lemonflow.domain.model.Attention
import io.github.vlukyanets.lemonflow.domain.model.EntryKind
import io.github.vlukyanets.lemonflow.domain.model.Measure
import io.github.vlukyanets.lemonflow.domain.model.PlannedItemId
import io.github.vlukyanets.lemonflow.domain.model.PlannedStatus
import io.github.vlukyanets.lemonflow.domain.plannedId
import io.github.vlukyanets.lemonflow.domain.runId
import io.github.vlukyanets.lemonflow.domain.tracking.BackgroundRun
import io.github.vlukyanets.lemonflow.domain.tracking.TimeEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RemindersTest {

    private val meeting = plannedId("meeting")
    private val standup = plannedId("standup")
    private val report = plannedId("report")

    private fun row(id: PlannedItemId, fixed: String?, status: PlannedStatus = PlannedStatus.PLANNED) =
        PlanRow(id, Measure.DURATION, Attention.FOCUS, status, 30, 5, 5, fixed?.let(::at))

    @Test
    fun `only open fixed-time items nobody has started get a reminder, lead before their start`() {
        val rows = listOf(
            row(meeting, "14:00"),
            row(report, null),
            row(plannedId("done"), "11:00", status = PlannedStatus.DONE),
            row(plannedId("started"), "12:00"),
            row(standup, "10:00"),
        )
        val entries = listOf(TimeEntry(entryId("1"), EntryKind.PLANNED, at("09:00"), at("09:10"), plannedItemId = plannedId("started")))

        val reminders = Reminders.of(rows, entries, min(5))

        assertEquals(listOf(Reminder(standup, at("09:55"), at("10:00")), Reminder(meeting, at("13:55"), at("14:00"))), reminders)
    }

    @Test
    fun `next is the first reminder after now`() {
        val reminders = Reminders.of(listOf(row(meeting, "14:00"), row(standup, "10:00")), emptyList(), min(5))

        assertEquals(at("09:55"), Reminders.next(reminders, at("09:00")))
        assertEquals(at("13:55"), Reminders.next(reminders, at("09:55")))
        assertNull(Reminders.next(reminders, at("13:55")))
    }

    @Test
    fun `a late alarm still posts every reminder due, each once`() {
        val reminders = Reminders.of(listOf(row(meeting, "10:05"), row(standup, "10:00")), emptyList(), min(5))

        // Went off at 10:00:30 instead of 09:55: both reminders are due, the 10:00 one still within grace.
        val due = Reminders.due(reminders, emptyMap(), at("09:00"), at("10:00:30"))
        assertEquals(listOf(standup, meeting), due.map { it.item })
        // Once posted, they aren't again.
        val posted = due.associate { it.item to it.start }
        assertEquals(emptyList(), Reminders.due(reminders, posted, at("09:00"), at("10:02")))
    }

    @Test
    fun `a reminder already due when its item is added comes at once`() {
        // At 09:58 a 10:00 item is added; its reminder was due at 09:55, before any recompute saw it.
        val reminders = Reminders.of(listOf(row(meeting, "10:00")), emptyList(), min(5))

        assertEquals(listOf(meeting), Reminders.due(reminders, emptyMap(), at("09:00"), at("09:58")).map { it.item })
    }

    @Test
    fun `a moved start reminds again`() {
        val reminders = Reminders.of(listOf(row(meeting, "11:00")), emptyList(), min(5))

        assertEquals(listOf(meeting), Reminders.due(reminders, mapOf(meeting to at("10:00")), at("09:00"), at("10:56")).map { it.item })
    }

    @Test
    fun `reminders due before the app came up are not replayed`() {
        val reminders = Reminders.of(listOf(row(meeting, "10:00")), emptyList(), min(5))

        assertEquals(emptyList(), Reminders.due(reminders, emptyMap(), at("09:57"), at("09:58")))
    }

    @Test
    fun `a reminder that would come after its item started is dropped`() {
        val reminders = Reminders.of(listOf(row(meeting, "10:00")), emptyList(), min(5))

        assertEquals(emptyList(), Reminders.due(reminders, emptyMap(), at("09:00"), at("10:02")))
    }

    @Test
    fun `checklist and background items with a fixed time get reminders until ticked or started`() {
        val call = plannedId("call")
        val laundry = plannedId("laundry")
        val rows = listOf(
            PlanRow(call, Measure.CHECK, Attention.FOCUS, PlannedStatus.PLANNED, null, 0, 0, at("15:00")),
            PlanRow(laundry, Measure.DURATION, Attention.BACKGROUND, PlannedStatus.PLANNED, 90, 0, 0, at("10:00")),
            PlanRow(plannedId("ticked"), Measure.CHECK, Attention.FOCUS, PlannedStatus.DONE, null, 0, 0, at("11:00")),
            PlanRow(plannedId("running"), Measure.DURATION, Attention.BACKGROUND, PlannedStatus.PLANNED, 40, 0, 0, at("12:00")),
        )
        val runs = listOf(BackgroundRun(runId("R"), plannedId("running"), at("11:50"), at("12:30")))

        val reminders = Reminders.of(rows, emptyList(), min(5), runs)

        assertEquals(
            listOf(Reminder(laundry, at("09:55"), at("10:00"), ReminderKind.BACKGROUND), Reminder(call, at("14:55"), at("15:00"), ReminderKind.CHECK)),
            reminders,
        )
    }

    @Test
    fun `lead zero reminds at the start`() {
        assertEquals(at("10:00"), Reminders.of(listOf(row(meeting, "10:00")), emptyList(), min(0)).single().at)
    }

    @Test
    fun `a snoozed reminder comes back while its item is open and keeps its start`() {
        val reminders = Reminders.of(listOf(row(meeting, "14:00")), emptyList(), min(5))
        assertEquals(reminders.single(), Reminders.afterSnooze(reminders, meeting, at("14:00")))
        // Moved to another time: that start has its own reminder.
        assertNull(Reminders.afterSnooze(reminders, meeting, at("13:00")))
    }

    private fun alarmRow(id: PlannedItemId, fixed: String, status: PlannedStatus = PlannedStatus.PLANNED) =
        row(id, fixed, status).copy(alarm = true)

    @Test
    fun `an alarm is due at the start itself, in place of the reminder`() {
        val wake = plannedId("wake")
        val reminders = Reminders.of(listOf(alarmRow(wake, "07:00"), row(standup, "10:00")), emptyList(), min(5))
        assertEquals(listOf(wake, standup), reminders.map { it.item })
        val alarm = reminders.first()
        assertEquals(true, alarm.alarm)
        assertEquals(at("07:00"), alarm.at)
        assertEquals(at("07:00"), alarm.start)
        assertEquals(false, reminders.last().alarm)
    }

    @Test
    fun `alarms ring with reminders switched off, reminders don't`() {
        val wake = plannedId("wake")
        val reminders = Reminders.of(listOf(alarmRow(wake, "07:00"), row(standup, "10:00")), emptyList(), min(5), reminders = false)
        assertEquals(listOf(wake), reminders.map { it.item })
    }

    @Test
    fun `an alarm of an item started or done is off`() {
        val wake = plannedId("wake")
        val entries = listOf(TimeEntry(entryId("1"), EntryKind.PLANNED, at("06:50"), null, plannedItemId = wake))
        assertEquals(emptyList(), Reminders.of(listOf(alarmRow(wake, "07:00")), entries, min(5)))
        assertEquals(emptyList(), Reminders.of(listOf(alarmRow(wake, "07:00", PlannedStatus.DONE)), emptyList(), min(5)))
    }

    @Test
    fun `a late alarm still rings within its grace, a late reminder doesn't`() {
        val wake = plannedId("wake")
        val reminders = Reminders.of(listOf(alarmRow(wake, "07:00"), row(meeting, "07:04")), emptyList(), min(5))
        // Delivered at 07:06: the alarm (start 07:00) rings, the 06:59 reminder for 07:04 is past its start.
        assertEquals(listOf(wake), Reminders.due(reminders, emptyMap(), at("06:00"), at("07:06")).map { it.item })
        // Ten minutes after the start the alarm is dropped too.
        assertEquals(emptyList(), Reminders.due(reminders, emptyMap(), at("06:00"), at("07:10")))
        // Posted once, it never rings again for that start.
        assertEquals(emptyList(), Reminders.due(reminders, mapOf(wake to at("07:00")), at("06:00"), at("07:06")))
    }

    @Test
    fun `next counts alarms at their start`() {
        val wake = plannedId("wake")
        val reminders = Reminders.of(listOf(alarmRow(wake, "07:00"), row(standup, "07:03")), emptyList(), min(5))
        assertEquals(at("06:58"), Reminders.next(reminders, at("06:00")))
        assertEquals(at("07:00"), Reminders.next(reminders.filter { it.alarm }, at("06:00")))
    }

    @Test
    fun `a snoozed reminder of an item started or done meanwhile stays away`() {
        val entries = listOf(TimeEntry(entryId("1"), EntryKind.PLANNED, at("13:58"), null, plannedItemId = meeting))
        assertNull(Reminders.afterSnooze(Reminders.of(listOf(row(meeting, "14:00")), entries, min(5)), meeting, at("14:00")))
        val done = Reminders.of(listOf(row(meeting, "14:00", status = PlannedStatus.DONE)), emptyList(), min(5))
        assertNull(Reminders.afterSnooze(done, meeting, at("14:00")))
    }
}
