package io.github.vlukyanets.lemonflow.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.ui.lock.AppLock

/**
 * Shown instead of the app when its database can't be opened (its Keystore key is gone or
 * unusable, the disk is full): try again, or delete everything as Settings -> Reset does
 * (BAK-7), which would be out of reach otherwise. Shows no data, as there is none to show.
 */
@Composable
fun DatabaseErrorScreen() {
    val app = appContainer()
    val context = LocalContext.current
    var confirming by rememberSaveable { mutableStateOf(false) }
    var resetFailed by rememberSaveable { mutableStateOf(false) }
    val prompt = stringResource(R.string.reset_title)

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(32.dp),
        ) {
            Image(painterResource(R.drawable.logo_parrot), contentDescription = null, modifier = Modifier.size(96.dp))
            Text(stringResource(R.string.db_error_title), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            Text(
                stringResource(R.string.db_error_text),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Button(onClick = { app.retryDatabase() }) { Text(stringResource(R.string.db_error_retry)) }
            TextButton(onClick = { confirming = true }) {
                Text(stringResource(R.string.reset_delete_everything), color = MaterialTheme.colorScheme.error)
            }
            if (resetFailed) {
                Text(stringResource(R.string.reset_failed), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
            }
        }
    }

    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(stringResource(R.string.reset_final_title)) },
            text = { Text(stringResource(R.string.reset_final_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirming = false
                    // Whether App lock was on can't be read now: whoever holds the phone passes
                    // its screen lock before wiping, when it has one.
                    fun reset() {
                        resetFailed = !app.resetEverything()
                    }
                    if (app.lock.isAvailable()) AppLock.authenticate(context, prompt) { passed -> if (passed) reset() } else reset()
                }) {
                    Text(stringResource(R.string.reset_delete_everything), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
