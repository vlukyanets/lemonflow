package io.github.vlukyanets.lemonflow

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import io.github.vlukyanets.lemonflow.ui.appContainer

/**
 * The launcher shortcuts (res/xml/shortcuts.xml). Not exported: the launcher starts a static
 * shortcut as this app, so only it, and no other app, can start a timer or an interruption here.
 * Shows nothing: does the command, opens Today in the app's own task and finishes.
 */
class ShortcutActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = appContainer()
        var open = MainActivity.ACTION_OPEN_TODAY
        when (intent.action) {
            ACTION_QUICK_ADD -> open = MainActivity.ACTION_QUICK_ADD
            ACTION_START_NEXT -> app.runShortcut { app.startNext() }
            ACTION_INTERRUPTION -> app.runShortcut { app.days.interrupt() }
        }
        startActivity(
            Intent(this, MainActivity::class.java)
                .setAction(open)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
    }

    companion object {
        // The same strings are in res/xml/shortcuts.xml.
        const val ACTION_QUICK_ADD = "io.github.vlukyanets.lemonflow.action.QUICK_ADD"
        const val ACTION_START_NEXT = "io.github.vlukyanets.lemonflow.action.START_NEXT"
        const val ACTION_INTERRUPTION = "io.github.vlukyanets.lemonflow.action.INTERRUPTION"
    }
}
