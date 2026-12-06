package io.github.vlukyanets.lemonflow.notify

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.vlukyanets.lemonflow.AppContainer
import io.github.vlukyanets.lemonflow.data.plannedItemId
import io.github.vlukyanets.lemonflow.ui.appContainer
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * The notification's own intents: its buttons, its delete intent (set only in the "Persistent" mode:
 * swiped away or "Clear all", post it again at once) and the refresh alarm. Not exported; only this app's pending intents
 * reach it.
 */
class StickyReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.appContainer()
        val item = intent.getStringExtra(EXTRA_ITEM)?.let(::plannedItemId)
        app.updateAsync(this) {
            when (intent.action) {
                ACTION_PAUSE -> app.days.pause()
                ACTION_DONE -> item?.let { app.days.setDone(it, true) }
                ACTION_INTERRUPT -> app.days.interrupt()
                ACTION_END_INTERRUPTION -> app.days.endInterruption()
                ACTION_RESUME, ACTION_START -> item?.let { app.days.start(it) }
                ACTION_START_RUN -> item?.let { app.days.startRun(it) }
                ACTION_REMIND -> app.reminders.fire(Instant.ofEpochMilli(intent.getLongExtra(EXTRA_AFTER, 0)))
                else -> Unit // ACTION_REPOST, ACTION_REFRESH: just post again.
            }
        }
    }

    companion object {
        const val ACTION_REPOST = "io.github.vlukyanets.lemonflow.action.REPOST"
        const val ACTION_REFRESH = "io.github.vlukyanets.lemonflow.action.REFRESH"
        const val ACTION_PAUSE = "io.github.vlukyanets.lemonflow.action.PAUSE"
        const val ACTION_DONE = "io.github.vlukyanets.lemonflow.action.DONE"
        const val ACTION_INTERRUPT = "io.github.vlukyanets.lemonflow.action.INTERRUPT"
        const val ACTION_END_INTERRUPTION = "io.github.vlukyanets.lemonflow.action.END_INTERRUPTION"
        const val ACTION_RESUME = "io.github.vlukyanets.lemonflow.action.RESUME"

        /** The reminder's Start button and the sticky notification's "Start next". */
        const val ACTION_START = "io.github.vlukyanets.lemonflow.action.START"

        /** REM-2: the reminder's Start button on a background item. */
        const val ACTION_START_RUN = "io.github.vlukyanets.lemonflow.action.START_RUN"

        /** The reminder alarm; [EXTRA_AFTER] is when it was set (epoch millis). */
        const val ACTION_REMIND = "io.github.vlukyanets.lemonflow.action.REMIND"
        const val EXTRA_ITEM = "item"
        const val EXTRA_AFTER = "after"
    }
}

/**
 * Posts the notification and sets the reminder alarm again after a reboot or an app update, and
 * when the exact-alarm permission is granted (system broadcasts only).
 */
class SystemEventsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in SYSTEM_ACTIONS) return
        // A reboot or an update clears the notification without the owner swiping it: show it again.
        val show = intent.action != AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        context.appContainer().updateAsync(this, show) {}
    }

    private companion object {
        val SYSTEM_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
        )
    }
}

/**
 * Runs [command], then refreshes both notifiers (and the widget with the sticky one), keeping
 * the receiver alive until all finish.
 */
internal fun AppContainer.updateAsync(receiver: BroadcastReceiver, show: Boolean = false, command: suspend () -> Unit) {
    val pending = receiver.goAsync()
    scope.launch {
        try {
            runCatching { command() }
            runCatching { sticky.update(show) }
            runCatching { reminders.update() }
        } finally {
            pending.finish()
        }
    }
}
