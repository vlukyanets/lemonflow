package io.github.vlukyanets.lemonflow.ui.attach

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.vlukyanets.lemonflow.AppContainer
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.data.AttachmentOwner
import io.github.vlukyanets.lemonflow.data.db.AttachmentEntity
import io.github.vlukyanets.lemonflow.data.db.ProjectEntity
import io.github.vlukyanets.lemonflow.ui.IconAction
import io.github.vlukyanets.lemonflow.ui.appContainer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** A project's attachments shown with an item's: the item's work happens inside its projects. */
data class InheritedAttachments(val project: ProjectEntity, val attachments: List<AttachmentEntity>)

/**
 * ATT-2: the attachments of [projects] (nearest first) for an item's or a project's screen. Each
 * shows once, under the nearest project that has it, and none of [own], already shown above.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun inheritedAttachments(
    app: AppContainer,
    projects: Flow<List<ProjectEntity>>,
    own: Flow<List<AttachmentEntity>?>,
): Flow<List<InheritedAttachments>> =
    projects.distinctUntilChanged().flatMapLatest { list ->
        if (list.isEmpty()) {
            flowOf(emptyList())
        } else {
            combine(list.map { p -> app.attachments.observe(AttachmentOwner.Project(p.id)).map { InheritedAttachments(p, it) } }) { it.toList() }
        }
    }.combine(own) { groups, mine ->
        val seen = mine.orEmpty().mapTo(HashSet()) { it.id }
        groups.mapNotNull { group -> group.copy(attachments = group.attachments.filter { seen.add(it.id) }).takeIf { it.attachments.isNotEmpty() } }
    }

/** The projects' attachments under an item's or a project's own, read-only, a heading for each project. */
@Composable
fun InheritedAttachmentsList(groups: List<InheritedAttachments>, onOpen: (String) -> Unit) {
    groups.forEach { group ->
        Text(
            stringResource(R.string.attachments_of_project, group.project.name),
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(top = 24.dp, bottom = 4.dp),
        )
        group.attachments.forEach { AttachmentRow(it, onClick = { onOpen(it.id) }) }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class AttachmentsViewModel(app: AppContainer, owner: AttachmentOwner) : ViewModel() {
    val host = LinkedAttachments(app, viewModelScope, owner)

    /** The item's title or the project's name. */
    val title: StateFlow<String?> = app.catalog.observe().map { catalog ->
        when (owner) {
            is AttachmentOwner.Item -> catalog.items.firstOrNull { it.id == owner.id }?.title
            is AttachmentOwner.Project -> catalog.project(owner.id)?.name
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Attachments of the projects above, nearest first; read-only here. */
    val inherited: StateFlow<List<InheritedAttachments>> = inheritedAttachments(
        app,
        app.catalog.observe().map { catalog ->
            when (owner) {
                is AttachmentOwner.Item -> catalog.items.firstOrNull { it.id == owner.id }?.let { catalog.path(it.projectId) }.orEmpty()
                is AttachmentOwner.Project -> catalog.path(owner.id).dropLast(1)
            }.reversed()
        },
        host.attachments,
    ).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
}

/** Attachments of an item (from Today) or a project (from the catalog); changes are saved at once. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AttachmentsScreen(owner: AttachmentOwner, onBack: () -> Unit, onOpen: (String) -> Unit) {
    val container = appContainer()
    val vm: AttachmentsViewModel = viewModel(key = "attachments:$owner") { AttachmentsViewModel(container, owner) }
    val title by vm.title.collectAsStateWithLifecycle()
    val inherited by vm.inherited.collectAsStateWithLifecycle()
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.attachments))
                        title?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                },
                navigationIcon = { IconAction(R.drawable.ic_arrow_back, stringResource(R.string.navigate_back), onBack) },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
            AttachmentsSection(vm.host, onOpen, Modifier.fillMaxWidth())
            InheritedAttachmentsList(inherited, onOpen)
        }
    }
}
