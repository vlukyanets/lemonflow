package io.github.vlukyanets.lemonflow.ui.catalog

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.data.Catalog
import io.github.vlukyanets.lemonflow.data.db.ProjectEntity
import io.github.vlukyanets.lemonflow.ui.IconAction

/**
 * One row of the project tree (CAT-5): an area ([projectId] null) or a project [depth] levels
 * under its area. [parent] is the row it folds under: the area's id or the parent project's.
 */
internal data class TreeRow(
    val key: String,
    val parent: String?,
    val areaId: String?,
    val projectId: String?,
    val name: String,
    val depth: Int,
    val color: Int?,
    val hasChildren: Boolean,
)

/**
 * The catalog as a tree to pick from: each live area, then its projects with their sub-projects
 * under them, in catalog order. Archived areas and projects, with everything under them, are
 * left out, and so is the subtree of [excluded] (a project can't move under itself).
 */
internal fun Catalog.pickTree(excluded: String? = null): List<TreeRow> {
    val children = projects.filter { it.parentProjectId != null }.groupBy { it.parentProjectId }
    val rows = mutableListOf<TreeRow>()
    fun shown(p: ProjectEntity) = !p.archived && p.id != excluded
    fun add(p: ProjectEntity, parent: String, depth: Int) {
        val kids = children[p.id].orEmpty().filter(::shown).sortedBy { it.sortOrder }
        rows += TreeRow("p:${p.id}", parent, null, p.id, p.name, depth, null, kids.isNotEmpty())
        kids.forEach { add(it, "p:${p.id}", depth + 1) }
    }
    areas.filter { !it.archived }.sortedBy { it.sortOrder }.forEach { area ->
        val top = projects.filter { it.areaId == area.id && it.parentProjectId == null && shown(it) }.sortedBy { it.sortOrder }
        rows += TreeRow("a:${area.id}", null, area.id, null, area.name, 0, area.color, top.isNotEmpty())
        top.forEach { add(it, "a:${area.id}", 1) }
    }
    return rows
}

/**
 * Picks a project (or, with [areasPickable], an area) from the catalog tree. Every branch starts
 * open; a chevron folds it. The current place is ticked.
 */
@Composable
internal fun ProjectTreeDialog(
    title: String,
    rows: List<TreeRow>,
    selectedProjectId: String?,
    onDismiss: () -> Unit,
    selectedAreaId: String? = null,
    areasPickable: Boolean = false,
    onPickArea: (String) -> Unit = {},
    onPickProject: (String) -> Unit,
) {
    var folded by rememberSaveable { mutableStateOf(emptySet<String>()) }
    val parentOf = remember(rows) { rows.associate { it.key to it.parent } }
    fun hidden(row: TreeRow): Boolean {
        var up = row.parent
        while (up != null) {
            if (up in folded) return true
            up = parentOf[up]
        }
        return false
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(rows.filterNot(::hidden), key = { it.key }) { row ->
                    val isArea = row.projectId == null
                    val pickable = !isArea || areasPickable
                    val isSelected = if (isArea) selectedProjectId == null && row.areaId == selectedAreaId else row.projectId == selectedProjectId
                    val expandedText = stringResource(if (row.key in folded) R.string.collapsed else R.string.expanded)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable(enabled = pickable, role = Role.RadioButton) {
                                if (isArea) onPickArea(checkNotNull(row.areaId)) else onPickProject(checkNotNull(row.projectId))
                            }
                            .semantics { selected = isSelected }
                            .padding(start = (row.depth * 20).dp),
                    ) {
                        if (row.hasChildren) {
                            IconAction(
                                R.drawable.ic_expand_more,
                                row.name,
                                { folded = if (row.key in folded) folded - row.key else folded + row.key },
                                // A folded branch's chevron points right, as in the catalog.
                                iconModifier = Modifier.semantics { stateDescription = expandedText }.rotate(if (row.key in folded) -90f else 0f),
                            )
                        } else {
                            Spacer(Modifier.width(48.dp))
                        }
                        if (row.color != null) {
                            Box(Modifier.size(12.dp).areaColor(row.color))
                            Spacer(Modifier.width(10.dp))
                        }
                        Text(
                            row.name,
                            style = if (isArea) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyLarge,
                            fontWeight = if (isSelected) FontWeight.SemiBold else null,
                            color = when {
                                isSelected -> MaterialTheme.colorScheme.primary
                                pickable -> MaterialTheme.colorScheme.onSurface
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (isSelected) {
                            Icon(
                                painterResource(R.drawable.ic_check),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 8.dp),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
