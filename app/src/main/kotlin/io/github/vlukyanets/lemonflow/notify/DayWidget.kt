package io.github.vlukyanets.lemonflow.notify

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.domain.model.PlannedItemId
import io.github.vlukyanets.lemonflow.ui.appContainer
import java.time.Instant

/**
 * The home screen widget (spec: Widget): what runs now or comes next, with the notification's
 * main buttons. No library and no update period: [StickyNotifier] redraws it each time it would
 * post the notification, and its refresh alarm keeps that going while a widget exists.
 */
class DayWidgetProvider : AppWidgetProvider() {
    /** A widget was added, or the launcher asks for a redraw (after a reboot, for one). */
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        context.appContainer().updateAsync(this) {}
    }
}

/** Draws [StickyView] into every LemonFlow widget on the home screen. */
internal class DayWidget(private val context: Context) {
    private val manager = AppWidgetManager.getInstance(context)
    private val component = ComponentName(context, DayWidgetProvider::class.java)

    /**
     * Redraws all widgets; false when there are none. [intent] gives the pending intent of a
     * [StickyReceiver] action, the same the notification's buttons use.
     */
    fun render(view: StickyView, now: Instant, intent: (String, PlannedItemId?) -> PendingIntent): Boolean {
        val ids = manager.getAppWidgetIds(component)
        if (ids.isEmpty()) return false
        val views = RemoteViews(context.packageName, R.layout.widget_day)
        // The root's id is android:id/background, so the launcher animates the app opening from it.
        views.setOnClickPendingIntent(android.R.id.background, openToday(context))
        views.setTextViewText(R.id.widget_title, view.title)
        views.setTextViewText(R.id.widget_text, view.text.orEmpty())
        views.setViewVisibility(R.id.widget_text, if (view.text == null) View.GONE else View.VISIBLE)

        val timer = view.timer
        if (timer != null) {
            // A chronometer counts on the elapsed-realtime clock: the same moment on that clock.
            val base = SystemClock.elapsedRealtime() + (timer.toEpochMilli() - now.toEpochMilli())
            views.setChronometer(R.id.widget_timer, base, null, true)
            views.setChronometerCountDown(R.id.widget_timer, view.countdown)
            views.setViewVisibility(R.id.widget_timer, View.VISIBLE)
        } else {
            views.setChronometer(R.id.widget_timer, 0, null, false)
            views.setViewVisibility(R.id.widget_timer, View.GONE)
        }

        val actions = view.actions.filter { it.onWidget }
        BUTTONS.forEachIndexed { index, id ->
            val action = actions.getOrNull(index)
            views.setViewVisibility(id, if (action == null) View.GONE else View.VISIBLE)
            if (action != null) {
                views.setImageViewResource(id, action.icon)
                views.setContentDescription(id, context.getString(action.label))
                views.setOnClickPendingIntent(id, intent(action.action, action.item))
            }
        }
        manager.updateAppWidget(ids, views)
        return true
    }

    /** BAK-7: just the app's name, before a reset wipes the data the widget was showing. */
    fun blank() {
        val ids = manager.getAppWidgetIds(component)
        if (ids.isEmpty()) return
        val views = RemoteViews(context.packageName, R.layout.widget_day)
        views.setOnClickPendingIntent(android.R.id.background, openToday(context))
        views.setTextViewText(R.id.widget_title, context.getString(R.string.app_name))
        views.setChronometer(R.id.widget_timer, 0, null, false)
        listOf(R.id.widget_text, R.id.widget_timer).plus(BUTTONS).forEach { views.setViewVisibility(it, View.GONE) }
        manager.updateAppWidget(ids, views)
    }

    private companion object {
        val BUTTONS = listOf(R.id.widget_action_1, R.id.widget_action_2)
    }
}
