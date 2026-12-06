package io.github.vlukyanets.lemonflow.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.github.vlukyanets.lemonflow.R

/**
 * PLAN-12: "Usually takes 45 min" with "Use", under an estimate that the days [itemId] was done
 * on disagree with; nothing when they agree or say too little. [current] is the estimate as
 * typed so far; [onUse] puts the usual time in its place.
 */
@Composable
fun EstimateHint(itemId: String?, current: Int?, onUse: (Int) -> Unit, modifier: Modifier = Modifier) {
    val days = appContainer().days
    val usual by produceState<Int?>(null, itemId, current) {
        value = itemId?.let { runCatching { days.suggestedMinutes(it, current) }.getOrNull() }
    }
    val minutes = usual ?: return
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier) {
        Text(
            stringResource(R.string.estimate_usually, minutesText(minutes.toLong())),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = { onUse(minutes) }) { Text(stringResource(R.string.estimate_use)) }
    }
}
