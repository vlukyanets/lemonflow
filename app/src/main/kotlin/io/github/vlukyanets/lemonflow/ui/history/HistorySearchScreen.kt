package io.github.vlukyanets.lemonflow.ui.history

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.domain.day.WorkDay
import io.github.vlukyanets.lemonflow.domain.model.PlannedStatus
import io.github.vlukyanets.lemonflow.ui.IconAction
import io.github.vlukyanets.lemonflow.ui.appContainer
import io.github.vlukyanets.lemonflow.ui.durationText
import io.github.vlukyanets.lemonflow.ui.joinDetails
import io.github.vlukyanets.lemonflow.ui.search.marked
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * DAY-11: finds an item, a project or unplanned work in the history and shows on which days it
 * was worked on and how much time it took. A hit opens up to its days; a day opens in History.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistorySearchScreen(onBack: () -> Unit, onOpenDay: (LocalDate) -> Unit) {
    val container = appContainer()
    val vm: HistorySearchViewModel = viewModel { HistorySearchViewModel(container) }
    val results by vm.results.collectAsStateWithLifecycle()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconAction(R.drawable.ic_arrow_back, stringResource(R.string.navigate_back), onBack) },
                title = {
                    TextField(
                        value = vm.query,
                        onValueChange = { vm.query = it },
                        placeholder = { Text(stringResource(R.string.history_search_hint)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                        ),
                        modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    )
                },
                actions = {
                    if (vm.query.isNotEmpty()) IconAction(R.drawable.ic_close, stringResource(R.string.search_clear), { vm.query = "" })
                },
            )
        },
    ) { padding ->
        val found = results
        if (found == null || found.isEmpty) {
            Box(Modifier.fillMaxSize().padding(padding).padding(24.dp), contentAlignment = Alignment.TopCenter) {
                Text(
                    stringResource(if (found == null) R.string.history_search_scope else R.string.history_search_nothing),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return@Scaffold
        }
        LazyColumn(contentPadding = padding, modifier = Modifier.fillMaxSize()) {
            section(R.string.search_items, found.items, vm, onOpenDay)
            section(R.string.history_search_projects, found.projects, vm, onOpenDay)
            section(R.string.unplanned_work, found.titles, vm, onOpenDay)
        }
    }
}

private fun LazyListScope.section(title: Int, hits: List<HistoryHit>, vm: HistorySearchViewModel, onOpenDay: (LocalDate) -> Unit) {
    if (hits.isEmpty()) return
    item(key = "header|$title") {
        Text(
            "${stringResource(title)} · ${hits.size}",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
        )
    }
    hits.forEach { hit ->
        val open = hit.key in vm.expanded
        item(key = hit.key) { HitRow(hit, open, onClick = { vm.toggle(hit.key) }) }
        if (open) {
            items(hit.totals.days, key = { "${hit.key}|${it.date}" }) { day -> DayRow(day, onClick = { onOpenDay(day.date) }) }
        }
    }
}

@Composable
private fun HitRow(hit: HistoryHit, open: Boolean, onClick: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val openText = stringResource(if (open) R.string.expanded else R.string.collapsed)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { stateDescription = openText }
            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                marked(hit.title),
                style = MaterialTheme.typography.bodyLarge,
                color = if (hit.inactive) muted else MaterialTheme.colorScheme.onSurface,
                textDecoration = if (hit.inactive) TextDecoration.LineThrough else null,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            hit.path?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            val days = hit.totals.days.size
            Text(
                listOf(pluralStringResource(R.plurals.history_search_days, days, days), durationText(hit.totals.total)).joinDetails(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Icon(
            painterResource(R.drawable.ic_expand_more),
            contentDescription = null,
            tint = muted,
            modifier = Modifier.rotate(if (open) 180f else 0f),
        )
    }
}

@Composable
private fun DayRow(day: WorkDay, onClick: () -> Unit) {
    val status = when (day.status) {
        PlannedStatus.DONE -> stringResource(R.string.done)
        PlannedStatus.RETURNED -> stringResource(R.string.returned)
        PlannedStatus.PLANNED, null -> null
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 32.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Text(day.date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(
            listOfNotNull(status, durationText(day.tracked).takeIf { !day.tracked.isZero }).joinDetails(),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
