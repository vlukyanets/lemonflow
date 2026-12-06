package io.github.vlukyanets.lemonflow.ui.attach

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.vlukyanets.lemonflow.AppContainer
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.data.db.AttachmentUse
import io.github.vlukyanets.lemonflow.ui.IconAction
import io.github.vlukyanets.lemonflow.ui.appContainer
import io.github.vlukyanets.lemonflow.data.db.AttachmentStorage
import io.github.vlukyanets.lemonflow.ui.DropdownField
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class AttachmentLibraryViewModel(private val app: AppContainer) : ViewModel() {
    private val _storedBytes = MutableStateFlow(0L)

    /** What the app's copies take on the phone. */
    val storedBytes: StateFlow<Long> = _storedBytes

    val library: StateFlow<List<AttachmentUse>?> = app.attachments.observeLibrary()
        .onEach { _storedBytes.value = runCatching { app.attachments.storedBytes() }.getOrDefault(0L) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val storage: StateFlow<AttachmentStorage?> = app.settings.observe().map { it.attachmentStorage }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun setStorage(storage: AttachmentStorage) {
        viewModelScope.launch { runCatching { app.settings.update { it.copy(attachmentStorage = storage) } } }
    }

    private val _deleted = Channel<Int?>(Channel.BUFFERED)

    /** How many attachments a cleanup deleted; null when it failed. */
    val deleted = _deleted.receiveAsFlow()

    fun deleteUnused() = cleanUp { app.attachments.deleteUnused() }

    fun deleteAll() = cleanUp { app.attachments.deleteAll() }

    private fun cleanUp(delete: suspend () -> Int) {
        viewModelScope.launch { _deleted.send(runCatching { delete() }.getOrNull()) }
    }
}

/**
 * Settings -> Attachments (spec: Attachments, cleanup): everything attached so far, where each is
 * used, and deleting the unused ones or all (files on the phone stay).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AttachmentLibraryScreen(onBack: () -> Unit, onOpen: (String) -> Unit) {
    val container = appContainer()
    val vm: AttachmentLibraryViewModel = viewModel { AttachmentLibraryViewModel(container) }
    val library by vm.library.collectAsStateWithLifecycle()
    val storedBytes by vm.storedBytes.collectAsStateWithLifecycle()
    val storage by vm.storage.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var unusedOnly by rememberSaveable { mutableStateOf(false) }
    var confirming by rememberSaveable { mutableStateOf<String?>(null) }
    val deletedTexts = LocalResources.current
    LaunchedEffect(vm) {
        vm.deleted.collect { count ->
            snackbar.showSnackbar(
                if (count == null) deletedTexts.getString(R.string.message_failed) else deletedTexts.getQuantityString(R.plurals.attachments_deleted, count, count),
            )
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.attachments)) },
                navigationIcon = { IconAction(R.drawable.ic_arrow_back, stringResource(R.string.navigate_back), onBack) },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val all = library ?: return@Scaffold
        val unused = all.filter { it.uses == 0 }
        val shown = if (unusedOnly) unused else all
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            item {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    storage?.let { current ->
                        DropdownField(
                            stringResource(R.string.attach_files_as),
                            listOf(
                                AttachmentStorage.ASK to stringResource(R.string.storage_ask),
                                AttachmentStorage.LINK to stringResource(R.string.storage_link),
                                AttachmentStorage.COPY to stringResource(R.string.storage_copy),
                            ),
                            current,
                            vm::setStorage,
                        )
                    }
                    Text(
                        pluralStringResource(R.plurals.attachments_summary, all.size, all.size) +
                            if (storedBytes > 0) stringResource(R.string.separator) + stringResource(R.string.copies_take, Formatter.formatShortFileSize(context, storedBytes)) else "",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        stringResource(R.string.attachments_library_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(enabled = unused.isNotEmpty(), onClick = { confirming = "unused" }) {
                            Text(stringResource(R.string.delete_unused_count, unused.size))
                        }
                        OutlinedButton(enabled = all.isNotEmpty(), onClick = { confirming = "all" }) {
                            Text(stringResource(R.string.delete_all))
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = !unusedOnly, onClick = { unusedOnly = false }, label = { Text(stringResource(R.string.filter_all)) })
                        FilterChip(selected = unusedOnly, onClick = { unusedOnly = true }, label = { Text(stringResource(R.string.filter_unused)) })
                    }
                }
            }
            if (shown.isEmpty()) {
                item {
                    Text(
                        stringResource(if (unusedOnly) R.string.library_no_unused else R.string.library_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            items(shown, key = { it.attachment.id }) { use ->
                val details = attachmentDetails(use.attachment)
                val usage = if (use.uses == 0) stringResource(R.string.attachment_unused) else pluralStringResource(R.plurals.attachment_uses, use.uses, use.uses)
                Row(Modifier.padding(horizontal = 16.dp)) {
                    AttachmentRow(use.attachment, onClick = { onOpen(use.attachment.id) }, details = listOf(details, usage).filter(String::isNotEmpty).joinToString(stringResource(R.string.separator)))
                }
            }
        }
    }

    when (confirming) {
        "unused" -> ConfirmDelete(R.string.delete_unused_title, R.string.delete_unused_text, onDismiss = { confirming = null }) {
            confirming = null
            vm.deleteUnused()
        }
        "all" -> ConfirmDelete(R.string.delete_all_title, R.string.delete_all_text, onDismiss = { confirming = null }) {
            confirming = null
            vm.deleteAll()
        }
    }
}

@Composable
private fun ConfirmDelete(title: Int, text: Int, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = { Text(stringResource(text)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
