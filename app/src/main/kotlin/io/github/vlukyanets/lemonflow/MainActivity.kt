package io.github.vlukyanets.lemonflow

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import io.github.vlukyanets.lemonflow.domain.catalog.SharedText
import io.github.vlukyanets.lemonflow.data.db.AppFont
import io.github.vlukyanets.lemonflow.ui.AppNavigation
import io.github.vlukyanets.lemonflow.ui.DatabaseErrorScreen
import io.github.vlukyanets.lemonflow.ui.appContainer
import io.github.vlukyanets.lemonflow.ui.lock.LockGate
import io.github.vlukyanets.lemonflow.ui.theme.LemonFlowTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.time.LocalDate

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            // The sticky notification needs this permission; once the owner answers, post or skip it.
            val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
                lifecycleScope.launch { runCatching { appContainer().sticky.update(show = true) } }
            }
            // Asked once per launch: a recreated activity (theme switch, rotation) doesn't ask again.
            var asked by rememberSaveable { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                if (!asked && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    asked = true
                    permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            // The font setting is read before the first screen, so it doesn't switch in mid-view;
            // until then the window background shows (the database opens in a moment anyway).
            val font by remember { appContainer().settings.observe().map { it.font }.distinctUntilChanged() }.collectAsState(null)
            val databaseFailed by appContainer().databaseFailed.collectAsState()
            if (databaseFailed) {
                LemonFlowTheme(AppFont.SYSTEM) { DatabaseErrorScreen() }
            } else {
                font?.let {
                    LemonFlowTheme(it) {
                        LockGate {
                            AppNavigation()
                        }
                    }
                }
            }
        }
        // A restored activity already handled its intent before it was recreated.
        if (savedInstanceState == null) handle(intent)
        // "Hide in recent apps", and App lock with it: no snapshot of the screen in the Recents list.
        lifecycleScope.launch {
            appContainer().settings.observe().map { it.hideInRecents || it.appLock }.distinctUntilChanged().collect { hide ->
                setRecentsScreenshotEnabled(!hide)
            }
        }
    }

    /** Opening the app brings back a sticky notification swiped away in the "Standard" mode. */
    override fun onStart() {
        super.onStart()
        appContainer().lock.onForeground()
        lifecycleScope.launch { runCatching { appContainer().sticky.update(show = true) } }
    }

    override fun onStop() {
        super.onStop()
        // A rotation or a theme switch recreates the activity; that is not leaving the app.
        if (!isChangingConfigurations) appContainer().lock.onBackground()
    }

    /** The notification tap reaches a running activity here (single top). */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    /**
     * The notification tap, [ShortcutActivity] and shares; all end on Today. This activity is
     * exported, so nothing here changes data: commands from shortcuts run in [ShortcutActivity].
     */
    private fun handle(intent: Intent) {
        val app = appContainer()
        when (intent.action) {
            ACTION_OPEN_TODAY -> app.requestToday()
            ACTION_QUICK_ADD -> app.requestToday(quickAdd = true)
            // PLAN-14: the evening notification's tap.
            ACTION_OPEN_TOMORROW -> app.requestToday(tomorrow = true)
            // DAY-9: only opens a day; a date that doesn't parse is ignored.
            ACTION_OPEN_HISTORY -> intent.getStringExtra(EXTRA_DATE)
                ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                ?.let(app::requestHistory)
            // CAT-12: the form on Today takes it from here; an empty share is ignored.
            Intent.ACTION_SEND -> SharedText.draft(
                intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString(),
                intent.getStringExtra(Intent.EXTRA_SUBJECT),
            )?.let(app::requestShare)
        }
    }

    companion object {
        /** Spec, Sticky notification: tapping it opens Today. */
        const val ACTION_OPEN_TODAY = "io.github.vlukyanets.lemonflow.action.OPEN_TODAY"

        /** Today with the add form open (the Quick add shortcut). */
        const val ACTION_QUICK_ADD = "io.github.vlukyanets.lemonflow.action.OPEN_QUICK_ADD"

        /** PLAN-14: the day screen on Tomorrow (the evening "plan tomorrow" notification). */
        const val ACTION_OPEN_TOMORROW = "io.github.vlukyanets.lemonflow.action.OPEN_TOMORROW"

        /** DAY-9: the day summary's tap opens [EXTRA_DATE] ("2026-12-05") in History. */
        const val ACTION_OPEN_HISTORY = "io.github.vlukyanets.lemonflow.action.OPEN_HISTORY"
        const val EXTRA_DATE = "io.github.vlukyanets.lemonflow.extra.DATE"
    }
}
