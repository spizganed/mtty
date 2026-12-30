package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.RequiresApi
import java.io.File

/**
 * The home screen widget for scripts: one pill for each file in `~/.shortcuts` of the Linux system in use (the folder
 * that Termux:Widget uses). A tap runs the script with bash in the background. Its mark and a notification tell how it ended.
 */
class ScriptsWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = update(context)

    companion object {
        /** The scripts of the Linux system in use: plain files of `~/.shortcuts` (hidden files and folders stay out), sorted. */
        fun scripts(context: Context): List<String> {
            val userland = (context.applicationContext as App).userland
            val d = userland.installed.value ?: return emptyList()
            val dir = File(userland.root(d), "root/.shortcuts")
            // A name with a quote cannot go into the shell line of [run]: it is not in the list.
            return dir.listFiles { f -> f.isFile && !f.name.startsWith(".") && '\'' !in f.name }?.map { it.name }?.sorted().orEmpty()
        }

        /** The scripts that run now. */
        private val running = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

        /** How the last run of each script went: its name, and true for no error. */
        private fun results(context: Context) = context.getSharedPreferences("script_results", Context.MODE_PRIVATE)

        /** Draws every scripts widget again from the folder. */
        fun update(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, ScriptsWidget::class.java))
            if (ids.isEmpty()) return
            manager.updateAppWidget(ids, if (Build.VERSION.SDK_INT >= 31) grid(context) else ServicesWidget.tooOld(context, R.layout.widget_scripts))
        }

        @RequiresApi(31)
        internal fun grid(context: Context) = RemoteViews(context.packageName, R.layout.widget_scripts).apply {
            val look = WidgetLook(context)
            val list = scripts(context)
            val results = results(context)
            look.box(this)
            look.ink(this, R.id.widget_empty) { it.secondary }
            setOnClickPendingIntent(
                android.R.id.background,
                PendingIntent.getActivity(
                    context, Notify.WIDGET_SCRIPTS_CODE, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
            setTextViewText(R.id.widget_empty, "No scripts yet. Put a script in ~/.shortcuts.")
            setViewVisibility(R.id.widget_empty, if (list.isEmpty()) View.VISIBLE else View.GONE)
            setViewVisibility(R.id.widget_list, if (list.isEmpty()) View.GONE else View.VISIBLE)
            setPendingIntentTemplate(
                R.id.widget_list,
                PendingIntent.getActivity(context, 3, Intent(context, WidgetAction::class.java), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
            )
            val items = RemoteViews.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(1)
            list.forEach { name -> items.addItem(name.hashCode().toLong(), pill(context, look, name, if (results.contains(name)) results.getBoolean(name, false) else null)) }
            setRemoteAdapter(R.id.widget_list, items.build())
        }

        /** One script. [ok]: how its last run went, null when it did not run yet. */
        @RequiresApi(31)
        private fun pill(context: Context, look: WidgetLook, name: String, ok: Boolean?) = RemoteViews(context.packageName, R.layout.widget_script).apply {
            val runs = name in running
            look.tint(this, R.id.row_line) { it.edge }
            setImageViewResource(R.id.row_mark, when {
                runs -> R.drawable.widget_spinner
                ok == null -> R.drawable.widget_play
                ok -> R.drawable.widget_check
                else -> R.drawable.widget_close
            })
            look.tint(this, R.id.row_mark) { p ->
                when {
                    runs -> p.accent
                    ok == null -> p.secondary
                    ok -> p.green
                    else -> look.failed(p)
                }
            }
            setContentDescription(R.id.row_mark, if (runs) "Working" else if (ok == null) "Not run yet" else if (ok) "Done" else "Failed")
            setTextViewText(R.id.row_title, name)
            look.ink(this, R.id.row_title) { it.label }
            setContentDescription(R.id.row_title, "Run $name")
            setOnClickFillInIntent(R.id.row_script, WidgetAction.fill("script", name))
        }

        /** Runs the script [name] in the background and posts how it ended: the exit code and the last output line. A script that runs does not start twice. */
        fun run(context: Context, name: String) {
            val app = context.applicationContext as App
            val d = app.userland.installed.value ?: return
            // The name comes from a file name: it goes into a shell line, so it must be one plain word.
            if (name.isEmpty() || name.contains('/') || name.contains('\'') || name.startsWith(".") || !File(app.userland.root(d), "root/.shortcuts/$name").isFile) return
            if (!running.add(name)) return
            if (!LinkService.running) context.startForegroundService(Intent(context, LinkService::class.java))
            Thread {
                update(app)
                var last = ""
                val code = try { app.userland.runIn(d, "cd ~ && bash ~/.shortcuts/'$name'") { if (it.isNotBlank()) last = it } } finally { running.remove(name) }
                results(app).edit().putBoolean(name, code == 0).apply()
                update(app)
                notify(app, name, code, last)
            }.start()
        }

        private fun notify(context: Context, name: String, code: Int, last: String) {
            val b = Notify.builder(context, Notify.SCRIPTS)
                .setContentTitle(if (code == 0) "$name finished" else "$name failed (exit $code)")
                .setAutoCancel(true)
            if (last.isNotBlank()) b.setContentText(last.take(200))
            Notify.post(context, name.hashCode(), b, Notify.SCRIPT_TAG)
        }
    }
}
