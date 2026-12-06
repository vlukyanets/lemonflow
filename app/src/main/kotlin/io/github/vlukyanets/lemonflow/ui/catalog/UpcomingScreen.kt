package io.github.vlukyanets.lemonflow.ui.catalog

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.data.Catalog
import io.github.vlukyanets.lemonflow.data.db.ItemEntity
import io.github.vlukyanets.lemonflow.domain.catalog.Due
import io.github.vlukyanets.lemonflow.ui.IconAction
import io.github.vlukyanets.lemonflow.ui.appContainer
import io.github.vlukyanets.lemonflow.ui.joinDetails
import io.github.vlukyanets.lemonflow.ui.timeText
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private data class UpcomingItem(val item: ItemEntity, val date: LocalDate, val time: LocalTime?, val path: String)

/** CAT-13: waiting one-off items dated from tomorrow on, soonest first, then by fixed time and title. */
private fun upcoming(catalog: Catalog, today: LocalDate): List<UpcomingItem> = catalog.plannable()
    .mapNotNull { item ->
        val date = item.scheduledDate?.let(LocalDate::parse) ?: return@mapNotNull null
        if (!Due.isUpcoming(item.kind, item.state, date, today)) return@mapNotNull null
        UpcomingItem(item, date, item.fixedTime?.let(LocalTime::parse), catalog.pathText(item.projectId))
    }
    .sortedWith(compareBy<UpcomingItem> { it.date }.thenBy(nullsLast()) { it.time }.thenBy { it.item.title.lowercase() })

/** CAT-13: read-only; a tap opens the item in its editor, nothing is planned from here. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpcomingScreen(onBack: () -> Unit, onEditItem: (itemId: String, projectId: String) -> Unit) {
    val container = appContainer()
    val catalog by remember { container.catalog.observe() }.collectAsStateWithLifecycle(null)
    var today by remember { mutableStateOf<LocalDate?>(null) }
    LaunchedEffect(Unit) { today = runCatching { container.days.refresh() }.getOrNull() ?: LocalDate.now() }
    val dateFormat = remember { DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.upcoming_title)) },
                navigationIcon = { IconAction(R.drawable.ic_arrow_back, stringResource(R.string.navigate_back), onBack) },
            )
        },
    ) { padding ->
        val current = catalog ?: return@Scaffold
        val day = today ?: return@Scaffold
        val list = remember(current, day) { upcoming(current, day) }
        if (list.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding).padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    stringResource(R.string.upcoming_empty),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return@Scaffold
        }
        LazyColumn(contentPadding = padding, modifier = Modifier.fillMaxSize()) {
            list.groupBy { it.date }.forEach { (date, entries) ->
                item(key = "date|$date") {
                    Text(
                        date.format(dateFormat),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
                    )
                }
                items(entries, key = { it.item.id }) { entry ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onEditItem(entry.item.id, entry.item.projectId) }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Text(entry.item.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            listOfNotNull(entry.time?.let { timeText(it) }, entry.path).joinDetails(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
