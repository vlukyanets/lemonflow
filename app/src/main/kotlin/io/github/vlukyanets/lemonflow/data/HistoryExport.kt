package io.github.vlukyanets.lemonflow.data

import io.github.vlukyanets.lemonflow.data.db.LemonFlowDatabase
import io.github.vlukyanets.lemonflow.domain.day.Csv
import io.github.vlukyanets.lemonflow.domain.day.DateRange
import io.github.vlukyanets.lemonflow.domain.model.EntryKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** DAY-10: the CSV's column names (8) and entry kinds, in the app's language. */
data class HistoryCsvLabels(
    val header: List<String>,
    val planned: String,
    val unplanned: String,
    val interruption: String,
)

/**
 * DAY-10: the history as CSV, a line per finished focus entry, oldest first: logical date, start,
 * end, minutes, kind, title, project path and area, times in [ZoneId] of the phone now (TRK-10).
 * UTF-8 with a byte order mark, so a spreadsheet reads Cyrillic right.
 */
class HistoryExport(private val db: suspend () -> LemonFlowDatabase, private val catalog: CatalogRepository) {
    private companion object {
        /** U+FEFF, written as a number: the character itself would be invisible in the source. */
        const val BYTE_ORDER_MARK = 0xFEFF
    }

    /** [range]: the logical days to export, null for all. */
    suspend fun write(output: OutputStream, labels: HistoryCsvLabels, range: DateRange?, zone: ZoneId = ZoneId.systemDefault()) {
        val dao = db().dayDao()
        val entries = dao.finishedEntries(range?.from?.toString() ?: "0000-01-01", range?.to?.toString() ?: "9999-12-31")
        val itemOfPlanned = dao.plannedItemRefs().associate { it.id to it.itemId }
        val all = catalog.observe().first()
        val items = all.items.associateBy { it.id }
        val time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        fun at(millis: Long) = time.format(Instant.ofEpochMilli(millis).atZone(zone))
        val rows = listOf(labels.header) + entries.map { entry ->
            val end = checkNotNull(entry.endMillis)
            val item = entry.plannedItemId?.let(itemOfPlanned::get)?.let(items::get)
            val project = item?.projectId ?: entry.projectId
            val areaId = project?.let(all::areaOf)
            listOf(
                entry.logicalDate,
                at(entry.startMillis),
                at(end),
                ((end - entry.startMillis + 30_000) / 60_000).toString(),
                when (entry.kind) {
                    EntryKind.PLANNED -> labels.planned
                    EntryKind.UNPLANNED -> labels.unplanned
                    EntryKind.INTERRUPTION -> labels.interruption
                },
                item?.title ?: entry.title.orEmpty(),
                project?.let { all.path(it).joinToString(" / ") { p -> p.name } }.orEmpty(),
                areaId?.let { id -> all.areas.firstOrNull { it.id == id }?.name }.orEmpty(),
            )
        }
        withContext(Dispatchers.IO) {
            output.bufferedWriter(Charsets.UTF_8).use { writer ->
                writer.write(BYTE_ORDER_MARK)
                writer.write(Csv.write(rows))
            }
        }
    }
}
