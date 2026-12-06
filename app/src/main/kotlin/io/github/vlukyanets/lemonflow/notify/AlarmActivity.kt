package io.github.vlukyanets.lemonflow.notify

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.data.db.AppFont
import io.github.vlukyanets.lemonflow.data.key
import io.github.vlukyanets.lemonflow.data.plannedItemId
import io.github.vlukyanets.lemonflow.domain.day.Reminder
import io.github.vlukyanets.lemonflow.domain.day.ReminderKind
import io.github.vlukyanets.lemonflow.domain.day.Reminders
import io.github.vlukyanets.lemonflow.ui.appContainer
import io.github.vlukyanets.lemonflow.ui.theme.LemonFlowTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import java.time.Instant
import java.util.Date

/**
 * REM-7: the ringing alarm's screen, shown over the lock screen and turning the screen on. The
 * ringing is the notification's own; this screen only shows it and closes once that
 * notification is gone (stopped, snoozed, started, timed out). On a locked phone with App lock
 * on it shows only the time, not the item; Start and Done ask to unlock first.
 */
class AlarmActivity : ComponentActivity() {

    private var shown by mutableStateOf<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        enableEdgeToEdge()
        shown = intent
        setContent {
            val current = shown?.let(::reminderOf)
            if (current == null) {
                LaunchedEffect(Unit) { finish() }
                return@setContent
            }
            val settings by remember { appContainer().settings.observe().catch {} }.collectAsState(null)
            LemonFlowTheme(settings?.font ?: AppFont.SYSTEM) {
                AlarmScreen(current, shown?.getStringExtra(EXTRA_TITLE).orEmpty(), settings?.appLock ?: true)
            }
        }
    }

    /** Another alarm while this one shows: the screen moves on to it. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        shown = intent
    }

    @Composable
    private fun AlarmScreen(reminder: Reminder, title: String, appLock: Boolean) {
        val keyguard = remember { getSystemService(KeyguardManager::class.java) }
        val notifications = remember { getSystemService(NotificationManager::class.java) }
        var locked by remember { mutableStateOf(keyguard.isKeyguardLocked) }
        LaunchedEffect(reminder) {
            while (true) {
                locked = keyguard.isKeyguardLocked
                val ringing = notifications.activeNotifications.any {
                    it.tag == reminder.item.key() && it.id == ReminderNotifier.ALARM_NOTIFICATION_ID
                }
                if (!ringing) finish()
                delay(500)
            }
        }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(32.dp),
            ) {
                Icon(
                    painterResource(R.drawable.ic_alarm),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(64.dp),
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    DateFormat.getTimeFormat(this@AlarmActivity).format(Date.from(reminder.start)),
                    style = MaterialTheme.typography.displayLarge,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    if (locked && appLock) stringResource(R.string.alarm_public_title) else title,
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(48.dp))
                Button(
                    onClick = { send(StickyReceiver.stopAlarm(this@AlarmActivity, reminder.item)) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                ) { Text(stringResource(R.string.alarm_stop), style = MaterialTheme.typography.titleMedium) }
                Spacer(Modifier.height(12.dp))
                OutlinedButton(
                    onClick = { send(StickyReceiver.snooze(this@AlarmActivity, reminder)) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                ) {
                    Text(stringResource(R.string.alarm_snooze, minutesText(this@AlarmActivity, Reminders.SNOOZE.toMinutes())))
                }
                Spacer(Modifier.height(12.dp))
                TextButton(
                    onClick = { act(reminder, keyguard) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text(stringResource(if (reminder.kind == ReminderKind.CHECK) R.string.done else R.string.start)) }
            }
        }
    }

    private fun send(intent: Intent) {
        sendBroadcast(intent)
        finish()
    }

    /** Start or Done changes the plan: on a locked phone the owner unlocks it first. */
    private fun act(reminder: Reminder, keyguard: KeyguardManager) {
        if (!keyguard.isKeyguardLocked) return send(StickyReceiver.act(this, reminder))
        keyguard.requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = send(StickyReceiver.act(this@AlarmActivity, reminder))
            },
        )
    }

    companion object {
        private const val EXTRA_ITEM = "item"
        private const val EXTRA_START = "start"
        private const val EXTRA_KIND = "kind"
        private const val EXTRA_TITLE = "title"

        fun intent(context: Context, reminder: Reminder, title: String): Intent = Intent(context, AlarmActivity::class.java)
            .putExtra(EXTRA_ITEM, reminder.item.key())
            .putExtra(EXTRA_START, reminder.start.toEpochMilli())
            .putExtra(EXTRA_KIND, reminder.kind.name)
            .putExtra(EXTRA_TITLE, title)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)

        private fun reminderOf(intent: Intent): Reminder? {
            val item = intent.getStringExtra(EXTRA_ITEM)?.let(::plannedItemId) ?: return null
            val start = Instant.ofEpochMilli(intent.getLongExtra(EXTRA_START, 0))
            val kind = intent.getStringExtra(EXTRA_KIND)?.let { runCatching { ReminderKind.valueOf(it) }.getOrNull() } ?: ReminderKind.FOCUS
            return Reminder(item, start, start, kind, alarm = true)
        }
    }
}
