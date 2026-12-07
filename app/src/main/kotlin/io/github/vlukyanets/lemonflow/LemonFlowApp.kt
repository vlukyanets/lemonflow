package io.github.vlukyanets.lemonflow

import android.app.ActivityManager
import android.app.Application
import android.app.NotificationManager
import android.app.UiModeManager
import android.content.res.Configuration
import android.os.LocaleList
import android.os.SystemClock
import io.github.vlukyanets.lemonflow.data.db.ThemeMode
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import com.mikepenz.aboutlibraries.Libs
import io.github.vlukyanets.lemonflow.data.CatalogRepository
import io.github.vlukyanets.lemonflow.data.DayRepository
import io.github.vlukyanets.lemonflow.data.HistoryExport
import io.github.vlukyanets.lemonflow.data.SettingsRepository
import io.github.vlukyanets.lemonflow.data.BackupRepository
import io.github.vlukyanets.lemonflow.data.AttachmentRepository
import io.github.vlukyanets.lemonflow.data.db.DatabaseFactory
import java.io.InputStream
import java.io.OutputStream
import io.github.vlukyanets.lemonflow.data.db.LemonFlowDatabase
import io.github.vlukyanets.lemonflow.data.planRows
import io.github.vlukyanets.lemonflow.domain.catalog.SharedDraft
import io.github.vlukyanets.lemonflow.domain.day.Sticky
import io.github.vlukyanets.lemonflow.domain.day.StickyContent
import kotlinx.coroutines.flow.first
import io.github.vlukyanets.lemonflow.notify.DaySummaryNotifier
import io.github.vlukyanets.lemonflow.notify.DayWidget
import io.github.vlukyanets.lemonflow.notify.PlanNudgeNotifier
import io.github.vlukyanets.lemonflow.notify.ReminderNotifier
import io.github.vlukyanets.lemonflow.notify.StickyNotifier
import io.github.vlukyanets.lemonflow.ui.lock.AppLock
import android.util.Log
import io.github.vlukyanets.lemonflow.data.readAgain
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import java.time.Clock
import java.time.LocalDate

class LemonFlowApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        lastLocales = resources.configuration.locales
        // Also brings the notification back after a force-stop, the next time the app runs.
        container.sticky.start()
        container.reminders.start()
        container.planNudge.start()
        container.daySummary.createChannel()
        container.startThemeSync()
    }

    /**
     * A new app language (Settings or the system's per-app language): channel names follow at
     * once, and the notification and the widget are drawn again in it.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val locales = newConfig.locales
        if (locales == lastLocales) return
        lastLocales = locales
        container.sticky.createChannel()
        container.reminders.createChannel()
        container.planNudge.createChannel()
        container.daySummary.createChannel()
        container.scope.launch { runCatching { container.sticky.update() } }
    }

    private var lastLocales: LocaleList? = null
}

/** Hand-made dependency container; one per process. */
class AppContainer(private val app: Application) {
    /**
     * Background work: one job failing (the database can't be opened, the disk is full) is
     * logged and ends only that job, never the app.
     */
    val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> Log.w(TAG, "Background work failed", e) },
    )

    private val openLock = Mutex()

    @Volatile
    private var database: LemonFlowDatabase? = null

    private val _databaseFailed = MutableStateFlow(false)

    /**
     * The database couldn't be opened (its Keystore key gone or unusable, the disk full): the app
     * shows a screen to try again or reset instead of its screens. Every read and write fails
     * at once until [retryDatabase].
     */
    val databaseFailed: StateFlow<Boolean> = _databaseFailed

    /**
     * Opens the database on first use and keeps it: Keystore and disk work, on an I/O thread.
     * The open is forced here (Room opens lazily), so a key that can't decrypt it fails now.
     */
    private val db: suspend () -> LemonFlowDatabase = {
        database ?: openLock.withLock {
            database ?: run {
                check(!_databaseFailed.value) { "The database could not be opened" }
                try {
                    withContext(Dispatchers.IO) {
                        val opened = DatabaseFactory.create(app)
                        try {
                            opened.openHelper.writableDatabase
                        } catch (e: Exception) {
                            opened.close()
                            throw e
                        }
                        opened
                    }.also { database = it }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "The database could not be opened", e)
                    _databaseFailed.value = true
                    throw e
                }
            }
        }
    }

    /** "Try again" on the error screen: opens the database anew; reads waiting for it go on. */
    fun retryDatabase() {
        _databaseFailed.value = false
        scope.launch {
            runCatching { db() }.onSuccess {
                readAgain()
                runCatching { sticky.update(show = true) }
                runCatching { reminders.update() }
            }
        }
    }

    val clock: Clock = Clock.systemUTC()
    val settings = SettingsRepository(db)
    val catalog = CatalogRepository(db, settings)
    val days = DayRepository(db, settings, clock)
    val sticky = StickyNotifier(app, days, settings, scope, clock)
    val reminders = ReminderNotifier(app, days, settings, scope, clock)
    val planNudge = PlanNudgeNotifier(app, days, catalog, settings, scope, clock)
    val daySummary = DaySummaryNotifier(app, days, settings, clock).also { summary ->
        days.onDayClosed = { date -> scope.launch { summary.post(date) } }
    }
    val attachments = AttachmentRepository(app, db, clock)
    private val backups = BackupRepository(db, clock)
    val lock = AppLock(app, settings, scope)

    init {
        // Opens the database at once, so it is ready by the first screen.
        scope.launch { runCatching { db() } }
        // Copies and file permissions a delete, copy or restore left behind when the process ended midway.
        scope.launch { runCatching { attachments.tidyUp(atStart = true) } }
    }

    /**
     * BAK-7: deletes everything the app holds, as clearing its data in system settings does
     * (database, files, settings, its Keystore key, file permissions, alarms); the system then
     * ends the process. The notifications go and the widget is blanked first, so nothing shows
     * the wiped data. False when the system refused, and nothing was deleted.
     */
    fun resetEverything(): Boolean {
        app.getSystemService(NotificationManager::class.java).cancelAll()
        runCatching { DayWidget(app).blank() }
        return app.getSystemService(ActivityManager::class.java).clearApplicationUserData()
    }

    /** [password] null: not encrypted (BAK-5). */
    suspend fun exportBackup(output: OutputStream, password: CharArray?) = backups.export(output, password)

    /** DAY-10: the history as CSV. */
    val historyExport = HistoryExport(db, catalog)

    /**
     * Replaces all data with the backup's, then brings the notifications in line with it and gives
     * up copies and file permissions no restored attachment needs.
     */
    suspend fun restoreBackup(open: () -> InputStream, password: CharArray?) {
        backups.restore(open, password)
        runCatching { attachments.tidyUp(atStart = false) }
        runCatching { sticky.update(show = true) }
        runCatching { reminders.update() }
        runCatching { planNudge.update() }
    }

    /**
     * Set to a new value each time the sticky notification is tapped; the UI goes back to Today
     * on every value it hasn't handled yet. 0 means no request in this process.
     */
    val openTodayRequests = MutableStateFlow(0L)

    /** The same for the "Quick add" shortcut: Today with the add sheet open (CAT-11). */
    val quickAddRequests = MutableStateFlow(0L)

    /**
     * CAT-12: a share waiting for its form on Today; the form clears it when saved or dismissed,
     * so a recreated activity shows it again and a handled one never comes back.
     */
    val sharedDrafts = MutableStateFlow<SharedDraft?>(null)

    fun requestShare(draft: SharedDraft) {
        sharedDrafts.value = draft
        requestToday()
    }

    /** DAY-9: the day summary's tap: that day in History. The time of the request makes each one new. */
    val openHistoryRequests = MutableStateFlow<Pair<Long, LocalDate>?>(null)

    fun requestHistory(date: LocalDate) {
        openHistoryRequests.value = SystemClock.elapsedRealtimeNanos() to date
    }

    /**
     * PLAN-14: the evening notification's tap opens Tomorrow: set to the [openTodayRequests] value
     * that asks for it, and cleared by the day screen once it has switched.
     */
    val tomorrowRequests = MutableStateFlow(0L)

    fun requestToday(quickAdd: Boolean = false, tomorrow: Boolean = false) {
        val request = SystemClock.elapsedRealtimeNanos()
        if (tomorrow) tomorrowRequests.value = request
        openTodayRequests.value = request
        if (quickAdd) quickAddRequests.value = request
    }

    /**
     * The "Start next" shortcut: starts what the sticky notification offers as next, when nothing
     * runs and something is left; otherwise does nothing (Today shows why).
     */
    suspend fun startNext() {
        val day = days.observeDay(days.refresh()).first()
        val boundaries = day.boundaries
        val state = Sticky.of(day.planRows(), day.entries, clock.instant(), boundaries.dayStartOf(day.date), boundaries.closeOf(day.date), day.runs)
        val idle = state.content as? StickyContent.Idle ?: return
        days.start(idle.next.item)
    }

    /** Runs a launcher shortcut's command off the activity, then refreshes both notifiers. */
    fun runShortcut(command: suspend () -> Unit) {
        scope.launch {
            runCatching { command() }
            runCatching { sticky.update() }
            runCatching { reminders.update() }
        }
    }

    private val uiModes = app.getSystemService(UiModeManager::class.java)

    /**
     * Hands the theme setting to the system, which keeps it for this app and applies it before the
     * first frame of the next launch (window background included), so no other theme flashes up.
     * The setting itself lives in the database, since the system can't be asked for it back.
     */
    fun startThemeSync() {
        scope.launch {
            settings.observe().map { it.theme }.distinctUntilChanged().collect { theme ->
                uiModes.setApplicationNightMode(
                    when (theme) {
                        ThemeMode.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO
                        ThemeMode.LIGHT -> UiModeManager.MODE_NIGHT_NO
                        ThemeMode.DARK -> UiModeManager.MODE_NIGHT_YES
                    },
                )
            }
        }
    }

    /**
     * Third-party notices, parsed once on an I/O thread from first access (the settings screen
     * touches it), so the licenses screen opens with its list ready instead of filling mid-transition.
     */
    val licenses: StateFlow<Libs?> by lazy {
        flow {
            val json = app.resources.openRawResource(R.raw.aboutlibraries).bufferedReader().use { it.readText() }
            emit(Libs.Builder().withJson(json).build())
        }.flowOn(Dispatchers.IO).stateIn(scope, SharingStarted.Eagerly, null)
    }
}

private const val TAG = "LemonFlow"
