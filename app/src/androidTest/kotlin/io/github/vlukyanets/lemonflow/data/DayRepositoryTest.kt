package io.github.vlukyanets.lemonflow.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.vlukyanets.lemonflow.data.db.LemonFlowDatabase
import io.github.vlukyanets.lemonflow.domain.model.EntryKind
import io.github.vlukyanets.lemonflow.domain.model.ItemKind
import io.github.vlukyanets.lemonflow.domain.model.ItemState
import io.github.vlukyanets.lemonflow.domain.model.PlannedStatus
import io.github.vlukyanets.lemonflow.domain.plan.AddOutcome
import io.github.vlukyanets.lemonflow.domain.tracking.EntryValidation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/** Planning, tracking and day close persisted through Room + SQLCipher. */
@RunWith(AndroidJUnit4::class)
class DayRepositoryTest {

    /** A clock the test moves by hand. */
    private class TestClock(var now: Instant) : Clock() {
        override fun instant(): Instant = now
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
    }

    private val zone = ZoneId.systemDefault()
    private val today = LocalDate.of(2026, 11, 27)
    private fun at(hour: Int, minute: Int = 0, date: LocalDate = today): Instant =
        LocalDateTime.of(date, java.time.LocalTime.of(hour, minute)).atZone(zone).toInstant()

    private lateinit var database: LemonFlowDatabase
    private lateinit var clock: TestClock
    private lateinit var settings: SettingsRepository
    private lateinit var catalog: CatalogRepository
    private lateinit var days: DayRepository

    @Before
    fun setUp() {
        System.loadLibrary("sqlcipher")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LemonFlowDatabase::class.java)
            .openHelperFactory(SupportOpenHelperFactory(ByteArray(32) { it.toByte() }))
            .build()
        clock = TestClock(at(10))
        settings = SettingsRepository { database }
        catalog = CatalogRepository({ database }, settings)
        days = DayRepository({ database }, settings, clock)
    }

    @After
    fun tearDown() = database.close()

    private suspend fun newItem(title: String, minutes: Int, kind: ItemKind = ItemKind.ONE_OFF): String {
        val area = catalog.addArea("Work", 0)
        val project = catalog.addProject("LemonFlow", areaId = area, parentId = null)
        val item = catalog.draftItem(project).copy(title = title, defaultMinutes = minutes, kind = kind)
        catalog.saveItem(item)
        return item.id
    }

    private suspend fun day(date: LocalDate = today) = days.observeDay(date).first()

    @Test
    fun planTrackInterruptAndFinish() = runBlocking {
        val itemId = newItem("Write spec", 60)

        assertEquals(today, days.refresh())
        assertEquals(AddOutcome.Add, days.addItem(itemId, today))
        assertEquals(ItemState.PLANNED, catalog.item(itemId)!!.state)
        val planned = plannedItemId(day().rows.single().planned.id)

        days.start(planned)
        clock.now = at(10, 20)
        days.interrupt("Call")
        clock.now = at(10, 30)
        assertEquals(planned, days.endInterruption())
        days.start(planned)
        clock.now = at(11, 0)
        days.setDone(planned, done = true)

        val data = day()
        assertEquals(listOf(EntryKind.PLANNED, EntryKind.INTERRUPTION, EntryKind.PLANNED), data.entries.map { it.kind })
        assertTrue(data.entries.none { it.isRunning })
        assertEquals("Call", data.entries[1].title)
        assertEquals(PlannedStatus.DONE, data.rows.single().planned.status)
        assertEquals(ItemState.DONE, catalog.item(itemId)!!.state)
    }

    @Test
    fun dayCloseReturnsOpenItemsAndCutsTheTimer() = runBlocking {
        // Set here, not taken from the default: close at 03:00 on the next calendar date.
        settings.update { it.copy(closeTime = LocalTime.of(3, 0)) }
        val itemId = newItem("Refactor", 90)
        days.addItem(itemId, today)
        val planned = plannedItemId(day().rows.single().planned.id)
        clock.now = at(23, 0)
        days.start(planned)

        clock.now = at(4, 0, today.plusDays(1))
        assertEquals(today.plusDays(1), days.refresh())

        val closed = day()
        assertTrue(closed.isClosed)
        assertEquals(PlannedStatus.RETURNED, closed.rows.single().planned.status)
        assertEquals(at(3, 0, today.plusDays(1)), closed.entries.single().end)
        assertEquals(ItemState.BACKLOG, catalog.item(itemId)!!.state)
        assertEquals(today.plusDays(1), days.refresh()) // idempotent
    }

    @Test
    fun todayIsNeverADayThatHasClosed() = runBlocking {
        settings.update { it.copy(closeTime = LocalTime.of(1, 0)) }
        days.addItem(newItem("Read", 30), today)
        clock.now = at(1, 30, today.plusDays(1))
        assertEquals(today.plusDays(1), days.refresh())
        assertTrue(day().isClosed)

        // The close moves later: by the settings it is still the closed day, but that one is done.
        settings.update { it.copy(closeTime = LocalTime.of(3, 0)) }
        assertEquals(today.plusDays(1), days.refresh())
    }

    @Test
    fun undoAfterTheDayClosedChangesNothing() = runBlocking {
        settings.update { it.copy(closeTime = LocalTime.of(3, 0)) }
        val itemId = newItem("Taxes", 30)
        days.addItem(itemId, today)
        val snapshot = days.remove(plannedItemId(day().rows.single().planned.id))!!
        clock.now = at(4, 0, today.plusDays(1))
        days.refresh()

        assertEquals(false, days.undo(snapshot))
        assertEquals(emptyList<Any>(), day().rows)
        assertEquals(ItemState.BACKLOG, catalog.item(itemId)!!.state)
    }

    @Test
    fun undoKeepsARenameMadeSince() = runBlocking {
        val itemId = newItem("Taxes", 30)
        days.addItem(itemId, today)
        val snapshot = days.remove(plannedItemId(day().rows.single().planned.id))!!
        catalog.saveItem(catalog.item(itemId)!!.copy(title = "Taxes 2026"))

        assertEquals(true, days.undo(snapshot))
        assertEquals("Taxes 2026", catalog.item(itemId)!!.title)
        assertEquals(ItemState.PLANNED, catalog.item(itemId)!!.state)
        assertEquals(1, day().rows.size)
    }

    @Test
    fun oneOffMovesToTomorrowAndRemovalKeepsTrackedTime() = runBlocking {
        val itemId = newItem("Taxes", 30)
        days.addItem(itemId, today)
        val planned = plannedItemId(day().rows.single().planned.id)
        days.start(planned)
        clock.now = at(10, 15)
        days.pause()

        val moved = days.addItem(itemId, today.plusDays(1))
        assertTrue(moved is AddOutcome.MoveFrom)
        assertEquals(emptyList<Any>(), day().rows)
        assertEquals(1, day(today.plusDays(1)).rows.size)

        val kept = day().entries.single()
        assertEquals(EntryKind.UNPLANNED, kept.kind)
        assertEquals("Taxes", kept.title)
        assertNull(kept.plannedItemId)
        assertEquals(Duration.ofMinutes(15), kept.duration(clock.now))
    }

    @Test
    fun overlappingPastEntryIsRefused() = runBlocking {
        days.refresh()
        val first = days.saveEntry(null, EntryKind.UNPLANNED, null, "Standup", null, at(9, 0), at(9, 30))
        assertEquals(EntrySaveResult.Saved, first)

        val second = days.saveEntry(null, EntryKind.UNPLANNED, null, "Mail", null, at(9, 15), at(9, 45))
        assertTrue((second as EntrySaveResult.Invalid).reason is EntryValidation.Overlaps)

        val future = days.saveEntry(null, EntryKind.UNPLANNED, null, "Later", null, at(9, 45), at(11, 0))
        assertEquals(EntrySaveResult.Invalid(EntryValidation.EndsInFuture), future)
    }
}
