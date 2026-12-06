package io.github.vlukyanets.lemonflow.notify

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.text.format.DateFormat
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.data.DayData
import io.github.vlukyanets.lemonflow.data.DayRepository
import io.github.vlukyanets.lemonflow.data.Settings
import io.github.vlukyanets.lemonflow.data.SettingsRepository
import io.github.vlukyanets.lemonflow.data.db.StickyDetail
import io.github.vlukyanets.lemonflow.data.db.StickyMode
import io.github.vlukyanets.lemonflow.data.key
import io.github.vlukyanets.lemonflow.data.plannedItemId
import io.github.vlukyanets.lemonflow.data.planRows
import io.github.vlukyanets.lemonflow.data.retryReads
import io.github.vlukyanets.lemonflow.domain.day.BackgroundUp
import io.github.vlukyanets.lemonflow.domain.day.NextUp
import io.github.vlukyanets.lemonflow.domain.day.Sticky
import io.github.vlukyanets.lemonflow.domain.day.StickyContent
import io.github.vlukyanets.lemonflow.domain.model.PlannedItemId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Date

/** What the sticky notification and the home screen widget show for today's state. */
internal class StickyView(
    val title: String,
    /** The state's line, with the background run's appended; null when there is nothing to add. */
    val text: String?,
    /** Base of the one chronometer: the focus timer's start, or a background run's end ([countdown]). */
    val timer: Instant?,
    val countdown: Boolean,
    val actions: List<StickyAction>,
)

/** A button: a [StickyReceiver] action, with the item it acts on. */
internal class StickyAction(
    @param:DrawableRes val icon: Int,
    @param:StringRes val label: Int,
    val action: String,
    val item: PlannedItemId? = null,
    /** Shown on the widget too, which has room for two icon-only buttons. */
    val onWidget: Boolean = true,
)

/**
 * The one silent notification (spec: Sticky notification). No foreground service: it is posted
 * after boot, after an update and when the app is opened, and refreshed by an inexact alarm at
 * the next slot boundary or day close. [StickyMode.PERSISTENT] posts it as ongoing and again
 * from its delete intent; [StickyMode.DISMISSIBLE] leaves it gone once swiped away until the app
 * is opened again ([update] with `show`). The home screen widget ([DayWidget]) is drawn here
 * too, from the same [StickyView], in every mode.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StickyNotifier(
    private val context: Context,
    private val days: DayRepository,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
    private val clock: Clock,
) {
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val mutex = Mutex()
    private val widget = DayWidget(context)

    /** The mode last posted with; a switch to another mode shows the notification at once. */
    private var lastMode: StickyMode? = null

    /** Each emission re-reads which day is today, so the observer follows the day across close. */
    private val refreshes = MutableSharedFlow<Unit>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Creates the channel and keeps the notification in step with today's data while the process lives. */
    fun start() {
        createChannel()
        refreshes.tryEmit(Unit)
        scope.launch {
            refreshes
                .flatMapLatest { flow { emitAll(combine(days.observeDay(days.refresh()), settings.observe(), ::Pair)) }.retryReads() }
                .collectLatest { (day, s) -> runCatching { post(day, s) } }
        }
    }

    /** Creates the channel, or renames it in the app's current language (the system keeps the rest). */
    fun createChannel() {
        val channel = NotificationChannel(CHANNEL_ID, context.getString(R.string.channel_sticky), NotificationManager.IMPORTANCE_LOW).apply {
            description = context.getString(R.string.channel_sticky_description)
            setShowBadge(false)
        }
        notifications.createNotificationChannel(channel)
    }

    /**
     * Recomputes and posts now; receivers await this before letting the process go. [show] also
     * brings back a [StickyMode.DISMISSIBLE] notification the owner swiped away (app opened, boot).
     */
    suspend fun update(show: Boolean = false) {
        post(days.observeDay(days.refresh()).first(), settings.get(), show)
        refreshes.tryEmit(Unit)
    }

    /** False when the permission is denied or notifications or the channel are off in system settings. */
    fun isAllowedBySystem(): Boolean =
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED &&
            notifications.areNotificationsEnabled() &&
            notifications.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE

    private suspend fun post(day: DayData, settings: Settings, show: Boolean = false) = mutex.withLock {
        val mode = settings.stickyMode
        val switched = lastMode != null && lastMode != mode
        lastMode = mode
        val now = clock.instant()
        val boundaries = day.boundaries
        val close = boundaries.closeOf(day.date)
        // The refresh alarm also closes the day (DAY-5), so one is set at close whatever the mode,
        // and even when the system blocks posting.
        val atClose = maxOf(close, now + Duration.ofMinutes(1)).toEpochMilli()
        val state = Sticky.of(day.planRows(), day.entries, now, boundaries.dayStartOf(day.date), close, day.runs)
        val titles = day.rows.associate { plannedItemId(it.planned.id) to it.item.title }
        val view = describe(state.content, state.background, titles)
        // The home screen widget shows the same, whatever the notification's mode.
        val widgets = widget.render(view, now, ::receiverIntent)
        // A swiped-away DISMISSIBLE notification stays away; only its text would need refreshing.
        val visible = mode == StickyMode.PERSISTENT || (mode == StickyMode.DISMISSIBLE && (show || switched || isShown()))
        val refreshAt = if (visible || widgets) state.nextUpdate.toEpochMilli() else atClose
        alarms.set(AlarmManager.RTC, refreshAt, receiverIntent(StickyReceiver.ACTION_REFRESH))
        if (!visible) {
            notifications.cancel(NOTIFICATION_ID)
            return@withLock
        }
        if (!isAllowedBySystem()) return@withLock
        val upcoming = state.upcoming.takeIf { settings.stickyDetail == StickyDetail.LIST }.orEmpty()
        notifications.notify(NOTIFICATION_ID, build(view, upcoming, titles, mode))
    }

    /** Whether the notification is on screen now (not swiped away or cleared). */
    private fun isShown(): Boolean = notifications.activeNotifications.any { it.id == NOTIFICATION_ID && it.tag == null }

    /** Each state's title, text, timer and buttons, for the notification and the widget alike. */
    private fun describe(content: StickyContent, background: BackgroundUp?, titles: Map<PlannedItemId, String>): StickyView {
        fun title(id: PlannedItemId?) = id?.let(titles::get).orEmpty()
        val separator = context.getString(R.string.separator)
        val actions = mutableListOf<StickyAction>()
        var timer: Instant? = null

        // Each state's own text; the background run's line is appended below.
        val (heading, text) = when (content) {
            is StickyContent.RunningItem -> {
                // The chronometer ticks the tracked time; a static "12 of 30 min" would go stale between refreshes.
                // Past the estimate the line counts whole minutes over; Sticky refreshes it on each one.
                val over = content.over?.toMinutes()
                val planned = when {
                    over == null -> content.plannedMinutes?.let { context.getString(R.string.of_planned, minutes(it.toLong())) }
                    over == 0L -> context.getString(R.string.sticky_estimate_used_up)
                    else -> context.getString(R.string.sticky_over_by, minutes(over))
                }
                timer = content.chronometerBase
                actions += StickyAction(R.drawable.ic_pause, R.string.pause, StickyReceiver.ACTION_PAUSE)
                actions += StickyAction(R.drawable.ic_check, R.string.done, StickyReceiver.ACTION_DONE, content.item)
                // Its icon is Pause's too: the widget's icon-only buttons leave it out.
                actions += StickyAction(R.drawable.ic_pause, R.string.interruption, StickyReceiver.ACTION_INTERRUPT, onWidget = false)
                title(content.item) to
                    listOfNotNull(planned, content.next?.let { nextLine(it, titles) }, overflowLine(content.overflow)).joinToString(separator)
            }
            is StickyContent.Interruption -> {
                timer = content.since
                actions += StickyAction(R.drawable.ic_play_arrow, R.string.end_interruption, StickyReceiver.ACTION_END_INTERRUPTION)
                (content.title ?: context.getString(R.string.interruption)) to
                    content.paused?.let { context.getString(R.string.sticky_paused, title(it)) }
            }
            is StickyContent.Unplanned -> {
                timer = content.since
                actions += StickyAction(R.drawable.ic_pause, R.string.stop, StickyReceiver.ACTION_PAUSE)
                (content.title ?: context.getString(R.string.unplanned_work)) to null
            }
            is StickyContent.Idle -> {
                val next = title(content.next.item)
                val heading = content.next.start
                    ?.let { context.getString(R.string.sticky_next_title_at, next, time(it)) }
                    ?: context.getString(R.string.sticky_next_title, next)
                val left = context.resources.getQuantityString(R.plurals.sticky_left, content.left, content.left)
                val fit = overflowLine(content.overflow) ?: context.getString(R.string.sticky_free, minutes(content.free.toMinutes()))
                content.resume?.let { actions += StickyAction(R.drawable.ic_play_arrow, R.string.resume, StickyReceiver.ACTION_RESUME, it) }
                // Start the next item without opening the app; Resume already covers it when it is the same.
                // The widget shows one Play button: Resume when there is one.
                if (content.next.item != content.resume) {
                    actions += StickyAction(
                        R.drawable.ic_play_arrow, R.string.start_next, StickyReceiver.ACTION_START, content.next.item,
                        onWidget = content.resume == null,
                    )
                }
                heading to left + separator + fit
            }
            is StickyContent.PlannedOut ->
                context.getString(R.string.sticky_planned_out) to context.getString(R.string.closes_at, time(content.close))
        }

        // BG-7: the one chronometer belongs to the focus timer; with none running it counts the run down.
        var countdown = false
        if (timer == null && background != null && !background.ready) {
            timer = background.end
            countdown = true
        }
        val runLine = background?.let {
            if (it.ready) context.getString(R.string.sticky_run_ready, title(it.item))
            else context.getString(R.string.sticky_run_ends, title(it.item), time(it.end))
        }
        val full = listOfNotNull(text?.takeIf { it.isNotEmpty() }, runLine).joinToString(separator)
        return StickyView(heading, full.ifEmpty { null }, timer, countdown, actions)
    }

    private fun build(view: StickyView, upcoming: List<NextUp>, titles: Map<PlannedItemId, String>, mode: StickyMode): Notification {
        val persistent = mode == StickyMode.PERSISTENT
        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setOngoing(persistent)
            .setOnlyAlertOnce(true)
            .setLocalOnly(true)
            .setCategory(Notification.CATEGORY_STATUS)
            .setContentIntent(openToday(context))
            .setShowWhen(false)
            .setContentTitle(view.title)
        // Swiped away or cleared: post it again at once.
        if (persistent) builder.setDeleteIntent(receiverIntent(StickyReceiver.ACTION_REPOST))
        view.timer?.let { builder.chronometer(it).setChronometerCountDown(view.countdown) }
        view.actions.forEach { builder.addAction(action(it.icon, it.label, it.action, it.item)) }
        val full = view.text
        if (full != null) builder.setContentText(full)
        // The "List" setting: expanded, the items still ahead follow the usual text, one per line.
        val lines = upcomingLines(upcoming, titles)
        if (lines.isNotEmpty()) {
            builder.setStyle(Notification.InboxStyle().also { style -> (listOfNotNull(full) + lines).forEach(style::addLine) })
        } else if (full != null) {
            builder.setStyle(Notification.BigTextStyle().bigText(full))
        }
        // On a secure lock screen set (in Android's settings) to hide sensitive content: no item
        // names and no buttons, only that there is a plan, with the timer when one runs.
        val public = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setShowWhen(false)
            .setContentTitle(context.getString(R.string.sticky_public_title))
        view.timer?.let { public.chronometer(it).setChronometerCountDown(view.countdown) }
        builder.setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(public.build())
        return builder.build()
    }

    /** "14:00  Meeting", "Report - doesn't fit"; at most [MAX_LINES], then "+2 more". */
    private fun upcomingLines(upcoming: List<NextUp>, titles: Map<PlannedItemId, String>): List<String> {
        val shown = upcoming.take(MAX_LINES).map { next ->
            val title = titles[next.item].orEmpty()
            next.start?.let { context.getString(R.string.sticky_line_at, time(it), title) }
                ?: context.getString(R.string.sticky_line_doesnt_fit, title)
        }
        val more = upcoming.size - shown.size
        return if (more > 0) shown + context.resources.getQuantityString(R.plurals.sticky_more, more, more) else shown
    }

    private fun Notification.Builder.chronometer(base: Instant): Notification.Builder =
        setUsesChronometer(true).setShowWhen(true).setWhen(base.toEpochMilli())

    private fun nextLine(next: NextUp, titles: Map<PlannedItemId, String>): String {
        val title = titles[next.item].orEmpty()
        return next.start?.let { context.getString(R.string.sticky_next_at, title, time(it)) } ?: context.getString(R.string.sticky_next, title)
    }

    private fun overflowLine(overflow: Duration): String? =
        if (overflow > Duration.ZERO) context.getString(R.string.sticky_doesnt_fit, minutes(overflow.toMinutes())) else null

    private fun minutes(total: Long): String {
        val h = total / 60
        val m = total % 60
        return when {
            h == 0L -> context.getString(R.string.duration_min, m)
            m == 0L -> context.getString(R.string.duration_h, h)
            else -> context.getString(R.string.duration_h_min, h, m)
        }
    }

    /** Device zone and 12/24 h setting (TRK-10). */
    private fun time(instant: Instant): String = DateFormat.getTimeFormat(context).format(Date.from(instant))

    private fun action(@DrawableRes icon: Int, @StringRes label: Int, action: String, item: PlannedItemId? = null): Notification.Action =
        Notification.Action.Builder(Icon.createWithResource(context, icon), context.getString(label), receiverIntent(action, item))
            // On a locked phone the button asks to unlock it first: whoever holds the phone
            // can't change the tracking from the lock screen.
            .setAuthenticationRequired(true)
            .build()

    private fun receiverIntent(action: String, item: PlannedItemId? = null): PendingIntent {
        val intent = Intent(context, StickyReceiver::class.java).setAction(action)
        item?.let { intent.putExtra(StickyReceiver.EXTRA_ITEM, it.key()) }
        return PendingIntent.getBroadcast(context, action.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private companion object {
        const val CHANNEL_ID = "sticky"
        const val NOTIFICATION_ID = 1
        const val MAX_LINES = 6
    }
}
