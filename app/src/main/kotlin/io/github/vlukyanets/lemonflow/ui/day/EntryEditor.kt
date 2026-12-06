package io.github.vlukyanets.lemonflow.ui.day

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlin.coroutines.cancellation.CancellationException
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.data.Catalog
import io.github.vlukyanets.lemonflow.data.DayData
import io.github.vlukyanets.lemonflow.data.DayRepository
import io.github.vlukyanets.lemonflow.domain.model.TimeEntryId
import io.github.vlukyanets.lemonflow.data.EntrySaveResult
import io.github.vlukyanets.lemonflow.data.key
import io.github.vlukyanets.lemonflow.data.plannedItemId
import io.github.vlukyanets.lemonflow.data.projectId
import io.github.vlukyanets.lemonflow.domain.model.Attention
import io.github.vlukyanets.lemonflow.domain.model.EntryKind
import io.github.vlukyanets.lemonflow.domain.model.Measure
import io.github.vlukyanets.lemonflow.domain.model.PlannedItemId
import io.github.vlukyanets.lemonflow.domain.model.ProjectId
import io.github.vlukyanets.lemonflow.domain.time.DayBoundaries
import io.github.vlukyanets.lemonflow.domain.tracking.EntryValidation
import io.github.vlukyanets.lemonflow.domain.tracking.TimeEntry
import io.github.vlukyanets.lemonflow.ui.DropdownField
import io.github.vlukyanets.lemonflow.ui.TimePickerDialog
import io.github.vlukyanets.lemonflow.ui.TimeWindowFields
import io.github.vlukyanets.lemonflow.ui.durationText
import io.github.vlukyanets.lemonflow.ui.timeText
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

data class EntryItemChoice(val id: PlannedItemId, val title: String)

data class ProjectChoice(val id: ProjectId, val path: String)

/** What the entry form and the unplanned-work dialog need to know about a day. */
data class EntryDay(
    val date: LocalDate,
    /** The day's boundaries in the device's current zone: times are entered there (TRK-10). */
    val boundaries: DayBoundaries,
    /** Timed focus items of the day's plan: the ones a focus entry can belong to. */
    val items: List<EntryItemChoice>,
    val projects: List<ProjectChoice>,
)

fun entryDay(day: DayData, catalog: Catalog): EntryDay = EntryDay(
    date = day.date,
    boundaries = day.boundaries.copy(zone = ZoneId.systemDefault()),
    items = day.rows
        .filter { it.item.measure == Measure.DURATION && it.item.attention == Attention.FOCUS }
        .map { EntryItemChoice(plannedItemId(it.planned.id), it.item.title) }
        .numbered(),
    projects = projectChoices(catalog),
)

/** PLAN-4: an item on the day more than once reads "Drive (1)", "Drive (2)", in plan order. */
private fun List<EntryItemChoice>.numbered(): List<EntryItemChoice> {
    val counts = groupingBy { it.title }.eachCount()
    val seen = HashMap<String, Int>()
    return map { choice ->
        if ((counts[choice.title] ?: 0) < 2) return@map choice
        val n = seen.merge(choice.title, 1, Int::plus) ?: 1
        choice.copy(title = "${choice.title} ($n)")
    }
}

/** Live projects for pickers, by their full path. */
fun projectChoices(catalog: Catalog): List<ProjectChoice> = catalog.projects
    .filter { !catalog.isProjectArchived(it.id) }
    .map { ProjectChoice(projectId(it.id), catalog.pathText(it.id)) }
    .sortedBy { it.path.lowercase() }

data class EntryForm(
    val kind: EntryKind,
    val plannedItemId: PlannedItemId?,
    val title: String?,
    val projectId: ProjectId?,
    val start: Instant,
    val end: Instant,
)

suspend fun DayRepository.saveEntry(id: TimeEntryId?, form: EntryForm): EntrySaveResult =
    saveEntry(id, form.kind, form.plannedItemId, form.title, form.projectId, form.start, form.end)

private enum class Picking { NONE, START, END }

/**
 * Adds ([entry] null) or edits a finished time entry by hand (TRK-8...TRK-10, DAY-8).
 * [onSave] returns the repository's verdict; the dialog stays open on an error.
 */
@Composable
fun EntryEditorDialog(
    day: EntryDay,
    entry: TimeEntry?,
    now: Instant,
    onSave: suspend (EntryForm) -> EntrySaveResult,
    onDelete: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val zone = day.boundaries.zone
    val (initialStart, initialEnd) = remember(entry?.id, day.date) { initialRange(day, entry, now) }
    var kind by rememberSaveable { mutableStateOf(entry?.kind ?: if (day.items.isEmpty()) EntryKind.UNPLANNED else EntryKind.PLANNED) }
    var itemKey by rememberSaveable { mutableStateOf(entry?.plannedItemId?.key() ?: day.items.firstOrNull()?.id?.key()) }
    var title by rememberSaveable { mutableStateOf(entry?.title.orEmpty()) }
    var projectKey by rememberSaveable { mutableStateOf(entry?.projectId?.key()) }
    var start by rememberSaveable { mutableStateOf(initialStart.atZone(zone).toLocalTime()) }
    var end by rememberSaveable { mutableStateOf(initialEnd.atZone(zone).toLocalTime()) }
    var picking by rememberSaveable { mutableStateOf(Picking.NONE) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    // Not saved: a rotation cuts the save (its transaction rolls back), and Save must work again.
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val errorFailed = stringResource(R.string.message_failed)

    val startInstant = day.boundaries.instantAt(day.date, start)
    val endInstant = day.boundaries.instantAt(day.date, end, atClose = true)

    val errorEmpty = stringResource(R.string.error_entry_empty)
    val errorFuture = stringResource(R.string.error_entry_future)
    val errorOutside = stringResource(R.string.error_entry_outside)
    val overlapTemplate = stringResource(R.string.error_entry_overlap)
    val kindLabels = entryKindLabels()
    val ranges = RangeTemplates(stringResource(R.string.time_range), stringResource(R.string.time_range_open))

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (entry == null) R.string.new_entry else R.string.edit_entry)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val kinds = buildList {
                    if (day.items.isNotEmpty() || kind == EntryKind.PLANNED) add(EntryKind.PLANNED)
                    add(EntryKind.UNPLANNED)
                    add(EntryKind.INTERRUPTION)
                }
                DropdownField(stringResource(R.string.kind), kinds.map { it to kindLabels.getValue(it) }, kind, { kind = it; error = null })
                if (kind == EntryKind.PLANNED) {
                    DropdownField(
                        stringResource(R.string.entry_item),
                        day.items.map { it.id.key() to it.title },
                        itemKey,
                        { itemKey = it; error = null },
                    )
                } else {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text(stringResource(R.string.title_optional)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (kind == EntryKind.UNPLANNED) {
                        ProjectField(day.projects, projectKey) { projectKey = it }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = { picking = Picking.START }, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.entry_from, timeText(start)))
                    }
                    OutlinedButton(onClick = { picking = Picking.END }, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.entry_to, timeText(end)))
                    }
                }
                if (endInstant > startInstant) {
                    Text(durationText(Duration.between(startInstant, endInstant)), style = MaterialTheme.typography.bodySmall)
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !saving && (kind != EntryKind.PLANNED || itemKey != null),
                onClick = {
                    val form = EntryForm(
                        kind = kind,
                        plannedItemId = itemKey?.takeIf { kind == EntryKind.PLANNED }?.let(::plannedItemId),
                        title = title.takeIf { kind != EntryKind.PLANNED },
                        projectId = projectKey?.takeIf { kind == EntryKind.UNPLANNED }?.let(::projectId),
                        start = startInstant,
                        end = endInstant,
                    )
                    saving = true
                    scope.launch {
                        val result = try {
                            onSave(form)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            error = errorFailed
                            saving = false
                            return@launch
                        }
                        when (result) {
                            EntrySaveResult.Saved -> onDismiss()
                            EntrySaveResult.OutsideDay -> error = errorOutside
                            is EntrySaveResult.Invalid -> when (val reason = result.reason) {
                                EntryValidation.Empty -> error = errorEmpty
                                EntryValidation.EndsInFuture, EntryValidation.StartsInFuture -> error = errorFuture
                                is EntryValidation.Overlaps ->
                                    error = overlapTemplate.format(conflictSummary(reason.conflict, day, kindLabels, ranges, zone))
                                EntryValidation.Ok -> onDismiss()
                            }
                        }
                        saving = false
                    }
                },
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            Row {
                if (onDelete != null) {
                    TextButton(onClick = { onDelete(); onDismiss() }) { Text(stringResource(R.string.delete)) }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        },
    )

    when (picking) {
        Picking.START -> TimePickerDialog(stringResource(R.string.entry_start_title), start, { picking = Picking.NONE }) {
            start = it
            error = null
            picking = Picking.NONE
        }
        Picking.END -> TimePickerDialog(stringResource(R.string.entry_end_title), end, { picking = Picking.NONE }) {
            end = it
            error = null
            picking = Picking.NONE
        }
        Picking.NONE -> Unit
    }
}

/**
 * An existing entry keeps its times. A new one on today ends now (rounded down to 5 minutes)
 * and lasts 30 minutes; on a past day it starts at the day start.
 */
private fun initialRange(day: EntryDay, entry: TimeEntry?, now: Instant): Pair<Instant, Instant> {
    if (entry != null) return entry.start to (entry.end ?: now)
    val open = day.boundaries.openOf(day.date)
    val close = day.boundaries.closeOf(day.date)
    return if (now in open..<close) {
        val local = now.atZone(day.boundaries.zone).truncatedTo(ChronoUnit.MINUTES)
        val end = local.minusMinutes((local.minute % 5).toLong()).toInstant()
        maxOf(open, end.minus(Duration.ofMinutes(30))) to end
    } else {
        val start = day.boundaries.dayStartOf(day.date)
        start to start.plus(Duration.ofMinutes(30))
    }
}

/** A plain-text description of an overlapping entry, kept as a string so it survives rotation. */
private fun conflictSummary(
    other: TimeEntry,
    day: EntryDay,
    kindLabels: Map<EntryKind, String>,
    ranges: RangeTemplates,
    zone: ZoneId,
): String {
    val name = other.plannedItemId?.let { id -> day.items.firstOrNull { it.id == id }?.title } ?: other.title ?: kindLabels.getValue(other.kind)
    fun clock(instant: Instant): LocalTime = instant.atZone(zone).toLocalTime().truncatedTo(ChronoUnit.MINUTES)
    val range = other.end?.let { ranges.closed.format(clock(other.start), clock(it)) } ?: ranges.open.format(clock(other.start))
    return "$name, $range"
}

/** The time range formats (R.string.time_range, time_range_open), read while composing. */
private class RangeTemplates(val closed: String, val open: String)

@Composable
fun entryKindLabels(): Map<EntryKind, String> = mapOf(
    EntryKind.PLANNED to stringResource(R.string.entry_kind_planned),
    EntryKind.UNPLANNED to stringResource(R.string.unplanned_work),
    EntryKind.INTERRUPTION to stringResource(R.string.interruption),
)

/** TRK-7: the optional project of unplanned work. */
@Composable
fun ProjectField(projects: List<ProjectChoice>, selected: String?, onSelect: (String?) -> Unit) {
    val none = stringResource(R.string.no_project)
    DropdownField(
        label = stringResource(R.string.project),
        options = listOf<Pair<String?, String>>(null to none) + projects.map { it.id.key() to it.path },
        selected = selected,
        onSelect = onSelect,
    )
}

/**
 * TRK-7: starts unplanned work with an optional title and project, and optional times of today
 * in the device's zone (TRK-10): "from" an earlier start, "to" when it is meant to end.
 * [onStart] returns the repository's verdict; the dialog stays open on an error.
 */
@Composable
fun StartUnplannedDialog(
    day: EntryDay,
    onStart: suspend (title: String, project: ProjectId?, from: Instant?, until: Instant?) -> EntrySaveResult,
    onDismiss: () -> Unit,
) {
    var title by rememberSaveable { mutableStateOf("") }
    var projectKey by rememberSaveable { mutableStateOf<String?>(null) }
    var from by rememberSaveable { mutableStateOf<LocalTime?>(null) }
    var to by rememberSaveable { mutableStateOf<LocalTime?>(null) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    // Not saved: a rotation cuts the start (its transaction rolls back), and Start must work again.
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val errorFailed = stringResource(R.string.message_failed)
    // Switched on, a time starts at now rounded down to 5 minutes.
    val now = remember {
        LocalTime.now(day.boundaries.zone).truncatedTo(ChronoUnit.MINUTES).let { it.minusMinutes((it.minute % 5).toLong()) }
    }

    val errorStartFuture = stringResource(R.string.error_start_future)
    val errorOutside = stringResource(R.string.error_start_outside)
    val overlapTemplate = stringResource(R.string.error_entry_overlap)
    val kindLabels = entryKindLabels()
    val ranges = RangeTemplates(stringResource(R.string.time_range), stringResource(R.string.time_range_open))

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.unplanned_work)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.title_optional)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                ProjectField(day.projects, projectKey) { projectKey = it }
                Text(stringResource(R.string.unplanned_times_hint), style = MaterialTheme.typography.bodySmall)
                TimeWindowFields(from, to, { f, t -> from = f; to = t; error = null }, base = now)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !saving,
                onClick = {
                    val start = from?.let { day.boundaries.instantAt(day.date, it) }
                    val until = to?.let { day.boundaries.instantAt(day.date, it, atClose = true) }
                    saving = true
                    scope.launch {
                        val result = try {
                            onStart(title, projectKey?.let(::projectId), start, until)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            error = errorFailed
                            saving = false
                            return@launch
                        }
                        when (result) {
                            EntrySaveResult.Saved -> onDismiss()
                            EntrySaveResult.OutsideDay -> error = errorOutside
                            is EntrySaveResult.Invalid -> when (val reason = result.reason) {
                                EntryValidation.StartsInFuture -> error = errorStartFuture
                                is EntryValidation.Overlaps ->
                                    error = overlapTemplate.format(conflictSummary(reason.conflict, day, kindLabels, ranges, day.boundaries.zone))
                                else -> onDismiss()
                            }
                        }
                        saving = false
                    }
                },
            ) { Text(stringResource(R.string.start)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
