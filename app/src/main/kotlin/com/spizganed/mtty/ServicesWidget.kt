package com.spizganed.mtty
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import android.app.Activity
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews

/**
 * The home screen widget: one row for each entry of services.toml, with its state, Start or Stop, and Open for an
 * entry with a port. The app pushes a new list each time a state changes (see [update]).
 */
class ServicesWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = update(context)

    companion object {
        /** Draws every services widget again from the current list and states. */
        fun update(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, ServicesWidget::class.java))
            if (ids.isEmpty()) return
            val services = (context.applicationContext as App).services
            val list = services.list.value
            val views = RemoteViews(context.packageName, R.layout.widget_services)
            // The ground of the widget opens the screen in the app. The widget has no title.
            views.setOnClickPendingIntent(
                R.id.widget_root,
                PendingIntent.getActivity(
                    context, 0, Intent(context, MainActivity::class.java).putExtra(Notify.EXTRA_SERVICES, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
            views.setViewVisibility(R.id.widget_empty, if (list.isEmpty()) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.widget_list, if (list.isEmpty()) View.GONE else View.VISIBLE)
            if (Build.VERSION.SDK_INT >= 31) {
                views.setPendingIntentTemplate(
                    R.id.widget_list,
                    PendingIntent.getActivity(context, 1, Intent(context, WidgetAction::class.java), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
                )
                val items = RemoteViews.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(1)
                list.forEach { s -> items.addItem(s.id.hashCode().toLong(), row(context, s, services.state(s.id))) }
                views.setRemoteAdapter(R.id.widget_list, items.build())
            } else {
                views.setTextViewText(R.id.widget_empty, "The widget needs Android 12 or later.")
                views.setViewVisibility(R.id.widget_empty, View.VISIBLE)
            }
            manager.updateAppWidget(ids, views)
        }

        private fun row(context: Context, s: SvcEntry, state: SvcState): RemoteViews {
            val r = RemoteViews(context.packageName, R.layout.widget_service_row)
            val color = context.getColor(
                when {
                    s.error != null || state == SvcState.Failed -> R.color.widget_failed
                    state == SvcState.Running -> R.color.widget_ok
                    state == SvcState.Starting -> R.color.widget_accent
                    else -> R.color.widget_muted
                },
            )
            r.setTextColor(R.id.row_dot, color)
            r.setTextViewText(R.id.row_label, s.label)
            val stateText = when {
                s.error != null -> "Error in the file"
                state == SvcState.Running -> "Running" + (s.port?.let { " · port $it" } ?: "")
                state == SvcState.Starting -> "Starting…"
                state == SvcState.Failed -> "Failed"
                else -> "Stopped"
            }
            // The dot and the Start or Stop button show a plain state. The line shows only what needs words.
            val words = s.error != null || state == SvcState.Failed || state == SvcState.Starting
            r.setViewVisibility(R.id.row_state, if (words) View.VISIBLE else View.GONE)
            r.setTextViewText(R.id.row_state, stateText)
            r.setContentDescription(R.id.row_dot, stateText)
            val on = state == SvcState.Running || state == SvcState.Starting
            r.setTextViewText(R.id.row_toggle, if (on) "Stop" else "Start")
            r.setContentDescription(R.id.row_toggle, (if (on) "Stop " else "Start ") + s.label)
            r.setOnClickFillInIntent(R.id.row_toggle, Intent().putExtra(WidgetAction.ACTION, if (on) "stop" else "start").putExtra(WidgetAction.ID, s.id))
            if (s.port != null && state == SvcState.Running) {
                r.setViewVisibility(R.id.row_open, View.VISIBLE)
                r.setContentDescription(R.id.row_open, "Open ${s.label} in the browser")
                r.setOnClickFillInIntent(R.id.row_open, Intent().putExtra(WidgetAction.ACTION, "open").putExtra(WidgetAction.ID, s.id))
            } else r.setViewVisibility(R.id.row_open, View.GONE)
            return r
        }
    }
}

/** Does what a widget button asks, then closes at once. It shows nothing. */
class WidgetAction : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as App
        val id = intent.getStringExtra(ID)
        // A new process has not read services.toml yet: read it now, or the tap finds no service.
        if (!app.services.loaded) app.services.reload()
        val svc = app.services.list.value.firstOrNull { it.id == id }
        when (intent.getStringExtra(ACTION)) {
            "start" -> if (id != null) {
                // The foreground service keeps the process alive while the service runs, as when the app starts it.
                if (!LinkService.running) startForegroundService(Intent(this, LinkService::class.java))
                app.services.start(id)
            }
            "stop" -> if (id != null) app.services.stop(id)
            "script" -> if (id != null) ScriptsWidget.run(this, id)
            "open" -> svc?.port?.let { p ->
                openLink(this, "http://127.0.0.1:$p/")
            }
        }
        ServicesWidget.update(this)
        finish()
    }

    companion object {
        const val ACTION = "action"
        const val ID = "id"
    }
}
