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

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import java.io.File

/**
 * The home screen widget for scripts: one row for each file in `~/.shortcuts` of the Linux system in use (the folder
 * that Termux:Widget uses). A tap runs the script with bash in the background and a notification tells how it ended.
 */
class ScriptsWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = update(context)

    companion object {
        /** The scripts of the Linux system in use: plain files of `~/.shortcuts` (hidden files and folders stay out), sorted. */
        fun scripts(context: Context): List<String> {
            val userland = (context.applicationContext as App).userland
            val d = userland.installed.value ?: return emptyList()
            val dir = File(userland.root(d), "root/.shortcuts")
            return dir.listFiles { f -> f.isFile && !f.name.startsWith(".") }?.map { it.name }?.sorted().orEmpty()
        }

        /** Draws every scripts widget again from the folder. */
        fun update(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, ScriptsWidget::class.java))
            if (ids.isEmpty()) return
            val list = scripts(context)
            val views = RemoteViews(context.packageName, R.layout.widget_scripts)
            views.setOnClickPendingIntent(
                R.id.widget_root,
                PendingIntent.getActivity(
                    context, 2, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
            views.setViewVisibility(R.id.widget_empty, if (list.isEmpty()) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.widget_list, if (list.isEmpty()) View.GONE else View.VISIBLE)
            if (Build.VERSION.SDK_INT >= 31) {
                views.setPendingIntentTemplate(
                    R.id.widget_list,
                    PendingIntent.getActivity(context, 3, Intent(context, WidgetAction::class.java), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
                )
                val items = RemoteViews.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(1)
                list.forEach { name ->
                    val r = RemoteViews(context.packageName, R.layout.widget_script_row)
                    r.setTextViewText(R.id.row_script, name)
                    r.setContentDescription(R.id.row_script, "Run $name")
                    r.setOnClickFillInIntent(R.id.row_script, Intent().putExtra(WidgetAction.ACTION, "script").putExtra(WidgetAction.ID, name))
                    items.addItem(name.hashCode().toLong(), r)
                }
                views.setRemoteAdapter(R.id.widget_list, items.build())
            } else {
                views.setTextViewText(R.id.widget_empty, "The widget needs Android 12 or later.")
                views.setViewVisibility(R.id.widget_empty, View.VISIBLE)
            }
            manager.updateAppWidget(ids, views)
        }

        /** Runs the script [name] in the background and posts how it ended: the exit code and the last output line. */
        fun run(context: Context, name: String) {
            val app = context.applicationContext as App
            val d = app.userland.installed.value ?: return
            // The name comes from a file name: it goes into a shell line, so it must be one plain word.
            if (name.isEmpty() || name.contains('/') || name.contains('\'') || name.startsWith(".") || !File(app.userland.root(d), "root/.shortcuts/$name").isFile) return
            if (!LinkService.running) context.startForegroundService(Intent(context, LinkService::class.java))
            Thread {
                var last = ""
                val code = app.userland.runIn(d, "cd ~ && bash ~/.shortcuts/'$name'") { if (it.isNotBlank()) last = it }
                notify(context, name, code, last)
            }.start()
        }

        private fun notify(context: Context, name: String, code: Int, last: String) {
            if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
            val b = Notification.Builder(context, Notify.ALERTS)
                .setSmallIcon(R.drawable.ic_notify).setColor(context.getColor(R.color.cat_orange))
                .setContentTitle(if (code == 0) "$name finished" else "$name failed (exit $code)")
                .setAutoCancel(true)
            if (last.isNotBlank()) b.setContentText(last.take(200))
            context.getSystemService(NotificationManager::class.java).notify(name.hashCode(), b.build())
        }
    }
}
