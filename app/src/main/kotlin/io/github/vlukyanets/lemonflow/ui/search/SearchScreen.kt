package io.github.vlukyanets.lemonflow.ui.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.domain.catalog.Snippet
import io.github.vlukyanets.lemonflow.ui.IconAction
import io.github.vlukyanets.lemonflow.ui.appContainer
import io.github.vlukyanets.lemonflow.ui.joinDetails

/**
 * CAT-9: one search across areas, projects, items with their notes, and attached texts and
 * links (never files). A hit opens the item or attachment, or shows the area or project in the
 * catalog.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(onBack: () -> Unit, onOpen: (SearchTarget) -> Unit) {
    val container = appContainer()
    val vm: SearchViewModel = viewModel { SearchViewModel(container) }
    val query = vm.query
    val results by vm.results.collectAsStateWithLifecycle()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconAction(R.drawable.ic_arrow_back, stringResource(R.string.navigate_back), onBack) },
                title = {
                    TextField(
                        value = query,
                        onValueChange = { vm.query = it },
                        placeholder = { Text(stringResource(R.string.search_hint)) },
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
                    if (query.isNotEmpty()) IconAction(R.drawable.ic_close, stringResource(R.string.search_clear), { vm.query = "" })
                },
            )
        },
    ) { padding ->
        val found = results
        if (found == null || found.isEmpty) {
            Box(Modifier.fillMaxSize().padding(padding).padding(24.dp), contentAlignment = Alignment.TopCenter) {
                Text(
                    stringResource(if (found == null) R.string.search_scope else R.string.search_nothing),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return@Scaffold
        }
        LazyColumn(contentPadding = padding, modifier = Modifier.fillMaxSize()) {
            section(R.string.search_places, found.places, onOpen)
            section(R.string.search_items, found.items, onOpen)
            section(R.string.search_attachments, found.attachments, onOpen)
        }
    }
}

private fun LazyListScope.section(title: Int, hits: List<SearchHit>, onOpen: (SearchTarget) -> Unit) {
    if (hits.isEmpty()) return
    item(key = "header|$title") {
        Text(
            "${stringResource(title)} · ${hits.size}",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
        )
    }
    items(hits, key = { it.target.toString() }) { hit -> HitRow(hit, onClick = { onOpen(hit.target) }) }
}

@Composable
private fun HitRow(hit: SearchHit, onClick: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
            marked(hit.title),
            style = MaterialTheme.typography.bodyLarge,
            color = if (hit.inactive) muted else MaterialTheme.colorScheme.onSurface,
            textDecoration = if (hit.inactive) TextDecoration.LineThrough else null,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        val usedIn = hit.usedIn?.let { names ->
            if (names.isEmpty()) stringResource(R.string.search_unattached) else stringResource(R.string.search_used_in, names.joinToString(", "))
        }
        val details = listOfNotNull(hit.path, usedIn)
        if (details.isNotEmpty()) {
            Text(details.joinDetails(), style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        hit.snippet?.let {
            Text(marked(it), style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The snippet with its hits in bold, in the accent colour. */
@Composable
internal fun marked(snippet: Snippet): AnnotatedString {
    val accent = MaterialTheme.colorScheme.primary
    return remember(snippet, accent) {
        buildAnnotatedString {
            append(snippet.text)
            snippet.hits.forEach { range ->
                addStyle(SpanStyle(fontWeight = FontWeight.Bold, color = accent), range.first, range.last + 1)
            }
        }
    }
}
