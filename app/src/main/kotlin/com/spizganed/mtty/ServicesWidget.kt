package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.platform.*

import android.app.Activity
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.compositeOver
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** One chat in the widget. [status] gives its mark, [state] is the word for it, [words] is that word with the question that waits. */
internal class WidgetChat(val session: Session, val status: ChatStatus, val state: String, val words: String)

/** What the chats widget says. [count] chats have the [status] of the headline [title], and [top] is the first of them. No news: [top] is null and [count] is 0. */
internal class WidgetNews(val chats: List<WidgetChat>, val status: ChatStatus, val count: Int, val title: String, val sub: String, val top: WidgetChat?)

/** What the user wants to know first. The list has the order of [activeOrder]; a headline has room for one thing, and a result says more than work. */
private val HEADLINES = listOf(ChatStatus.NeedsYou, ChatStatus.Failed, ChatStatus.Done, ChatStatus.Working, ChatStatus.Limit)

/** The chats, counts and words of the widget, from the open [sessions]. A terminal is no chat. */
internal fun widgetNews(sessions: List<Session>, unread: Set<String>): WidgetNews {
    val open = activeOrder(sessions.filter { it.window != SHELL }, unread).map { it to chatStatus(it, it.name in unread) }
    val chats = open.map { (s, st) ->
        val (state, shown) = listWords(s, st)
        val asks = s.prompt?.question?.replace(Regex("\\s+"), " ")?.trim()?.take(QUESTION)
        WidgetChat(s, shown, state, if (asks.isNullOrEmpty()) state else "$state · $asks")
    }
    val news = open.map { it.second }.groupingBy { it }.eachCount()
    val first = HEADLINES.firstOrNull { it in news }
        ?: return WidgetNews(chats, ChatStatus.Idle, 0, "All quiet", if (chats.isEmpty()) "No chats open" else if (chats.size == 1) "1 chat open" else "${chats.size} chats open", null)
    val count = news.getValue(first)
    fun word(st: ChatStatus) = when (st) {
        ChatStatus.NeedsYou -> if (news[st] == 1) "Needs you" else "Need you"
        ChatStatus.Limit -> "At the limit"
        else -> st.name
    }
    val rest = ChatStatus.entries.filter { it != ChatStatus.Idle && it != first && it in news }.joinToString(" · ") { "${news[it]} ${word(it).lowercase()}" }
    return WidgetNews(chats, first, count, word(first), rest, chats[open.indexOfFirst { it.second == first }])
}

/** The longest question that goes to the launcher. */
private const val QUESTION = 80

/**
 * The home screen widget for chats and servers. One widget with a layout for each size: one line, small, normal, and big with the servers
 * (services.toml). The launcher picks the layout, also while the user resizes. The app pushes a new state each time one changes ([update]).
 */
class ServicesWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = update(context)

    companion object {
        /** Draws every chats widget again. */
        fun update(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, ServicesWidget::class.java))
            if (ids.isEmpty()) return
            manager.updateAppWidget(ids, if (Build.VERSION.SDK_INT >= 31) sized(context.applicationContext as App) else tooOld(context, R.layout.widget_chats).apply { setViewVisibility(R.id.widget_foot, View.GONE) })
        }

        /** The widget before Android 12: a line of text. */
        internal fun tooOld(context: Context, layout: Int) = RemoteViews(context.packageName, layout).apply {
            setViewVisibility(R.id.widget_list, View.GONE)
            setTextViewText(R.id.widget_empty, "The widget needs Android 12 or later.")
            setViewVisibility(R.id.widget_empty, View.VISIBLE)
        }

        /** The most chats in the list: a widget has a size limit in Android. */
        private const val CHATS = 12

        /** The layouts by the smallest size (dp) that each one needs. The launcher takes the closest one that fits. */
        @RequiresApi(31)
        internal fun sized(app: App): RemoteViews {
            val look = WidgetLook(app)
            val news = widgetNews(app.mttyd.sessions.value, app.unread.sessions.value)
            val voice = app.getSharedPreferences("mtty", Context.MODE_PRIVATE).getBoolean(LaunchPrefs.VOICE_MODE, true)
            val views = RemoteViews(mapOf(
                SizeF(110f, 40f) to line(app, look, news, voice = false),
                SizeF(220f, 40f) to line(app, look, news, voice),
                SizeF(110f, 110f) to small(app, look, news, voice),
                SizeF(220f, 120f) to chats(app, look, news, voice, servers = false),
                SizeF(220f, 240f) to chats(app, look, news, voice, servers = true),
            ))
            loadIcons(app)
            return views
        }

        @RequiresApi(31)
        private fun line(app: App, look: WidgetLook, news: WidgetNews, voice: Boolean) = frame(app, look, R.layout.widget_chats_line, voice).apply {
            val top = news.top
            setTextViewText(R.id.widget_title, top?.let { chatName(it.session, it.session.name) } ?: news.title)
            setTextViewText(R.id.widget_sub, top?.state ?: news.sub)
            look.ink(this, R.id.widget_title) { it.label }
            look.ink(this, R.id.widget_sub) { if (news.status == ChatStatus.NeedsYou) it.accentText else it.secondary }
            mark(this, R.id.widget_mark, look, news.status, top?.state)
            if (top != null) setOnClickPendingIntent(android.R.id.background, tap(app, OPEN_CODE, "chat", top.session.name))
        }

        @RequiresApi(31)
        private fun small(app: App, look: WidgetLook, news: WidgetNews, voice: Boolean) = frame(app, look, R.layout.widget_chats_small, voice).apply {
            setViewVisibility(R.id.widget_count, if (news.count > 0) View.VISIBLE else View.GONE)
            setTextViewText(R.id.widget_count, news.count.toString())
            setTextViewText(R.id.widget_title, news.title)
            setTextViewTextSize(R.id.widget_title, TypedValue.COMPLEX_UNIT_SP, if (news.count > 0) 14.5f else 16f)
            setTextViewText(R.id.widget_sub, news.sub)
            look.ink(this, R.id.widget_count) { p ->
                when (news.status) {
                    ChatStatus.NeedsYou -> p.accent
                    ChatStatus.Failed -> look.failed(p)
                    ChatStatus.Done -> p.green
                    ChatStatus.Working -> p.blue
                    else -> p.label
                }
            }
            look.ink(this, R.id.widget_title) { it.label }
            look.ink(this, R.id.widget_sub) { it.secondary }
            if (news.count == 1 && news.top != null) setOnClickPendingIntent(android.R.id.background, tap(app, OPEN_CODE, "chat", news.top.session.name))
        }

        @RequiresApi(31)
        private fun chats(app: App, look: WidgetLook, news: WidgetNews, voice: Boolean, servers: Boolean) = frame(app, look, R.layout.widget_chats, voice).apply {
            look.ink(this, R.id.widget_new_text) { it.onAccent }
            look.ink(this, R.id.widget_voice_text) { it.label }
            val rows = news.chats.take(CHATS).map { it.session.name.hashCode().toLong() to chatRow(app, look, it) }.toMutableList()
            val list = if (servers) app.services.list.value else emptyList()
            if (rows.isNotEmpty() && list.isNotEmpty()) rows += 0L to RemoteViews(app.packageName, R.layout.widget_split).also { v -> look.tint(v, R.id.row_split) { it.separator.compositeOver(look.ground(it)) } }
            list.forEach { rows += it.id.hashCode().toLong() to serverRow(app, look, it, app.services.state(it.id)) }
            setViewVisibility(R.id.widget_list, if (rows.isEmpty()) View.GONE else View.VISIBLE)
            setViewVisibility(R.id.widget_empty, if (rows.isEmpty()) View.VISIBLE else View.GONE)
            setTextViewText(R.id.widget_empty, news.sub)
            look.ink(this, R.id.widget_empty) { it.secondary }
            setPendingIntentTemplate(
                R.id.widget_list,
                PendingIntent.getActivity(app, ROWS_CODE, Intent(app, WidgetAction::class.java), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
            )
            val items = RemoteViews.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(3)
            rows.forEach { (id, v) -> items.addItem(id, v) }
            setRemoteAdapter(R.id.widget_list, items.build())
        }

        /** What every layout has: the ground, which opens the app, and the buttons New Chat and Voice. */
        @RequiresApi(31)
        private fun frame(app: App, look: WidgetLook, layout: Int, voice: Boolean) = RemoteViews(app.packageName, layout).apply {
            look.box(this)
            look.tint(this, R.id.widget_new_fill) { it.accent }
            look.tint(this, R.id.widget_new_icon) { it.onAccent }
            look.tint(this, R.id.widget_voice_line) { it.edge }
            look.tint(this, R.id.widget_voice_icon) { it.label }
            setViewVisibility(R.id.widget_voice, if (voice) View.VISIBLE else View.GONE)
            setOnClickPendingIntent(R.id.widget_new, tap(app, NEW_CODE, "new"))
            setOnClickPendingIntent(R.id.widget_voice, tap(app, VOICE_CODE, "voice"))
            setOnClickPendingIntent(
                android.R.id.background,
                PendingIntent.getActivity(
                    app, Notify.WIDGET_SERVICES_CODE, Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
        }

        // Request codes of the PendingIntents that open WidgetAction, each its own (the scripts widget has 3).
        private const val ROWS_CODE = 1
        private const val NEW_CODE = 4
        private const val VOICE_CODE = 5
        private const val OPEN_CODE = 6

        private fun tap(app: App, code: Int, action: String, id: String = "") = PendingIntent.getActivity(
            app, code, WidgetAction.fill(action, id).setClass(app, WidgetAction::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        /** The mark of a [status]: a dot, the hourglass, a check or an X. [words] say it to a screen reader. */
        @RequiresApi(31)
        private fun mark(v: RemoteViews, id: Int, look: WidgetLook, status: ChatStatus, words: String?) {
            v.setViewVisibility(id, if (status == ChatStatus.Idle) View.GONE else View.VISIBLE)
            v.setImageViewResource(id, when (status) {
                ChatStatus.Working -> R.drawable.widget_glass
                ChatStatus.Done -> R.drawable.widget_check
                ChatStatus.Failed -> R.drawable.widget_close
                else -> R.drawable.widget_dot
            })
            look.tint(v, id) { p ->
                when (status) {
                    ChatStatus.NeedsYou -> p.accent
                    ChatStatus.Working -> p.blue
                    ChatStatus.Done -> p.green
                    ChatStatus.Failed -> look.failed(p)
                    else -> look.off(p)
                }
            }
            v.setContentDescription(id, words)
        }

        @RequiresApi(31)
        private fun chatRow(app: App, look: WidgetLook, c: WidgetChat) = RemoteViews(app.packageName, R.layout.widget_chat_row).apply {
            val s = c.session
            val pic = icon(app, s.path)
            setViewVisibility(R.id.row_icon, if (pic != null) View.VISIBLE else View.GONE)
            setViewVisibility(R.id.row_initials, if (pic != null) View.GONE else View.VISIBLE)
            if (pic != null) setImageViewBitmap(R.id.row_icon, pic)
            val folder = folderName(s.path) ?: "/"
            setTextViewText(R.id.row_initials, folderInitials(folder))
            look.ink(this, R.id.row_initials) { readable(projectColor(folder), look.ground(it), 4.5f) }
            look.tint(this, R.id.row_face_line) { it.edge }
            setTextViewText(R.id.row_title, chatName(s, s.name))
            look.ink(this, R.id.row_title) { it.label }
            setTextViewText(R.id.row_words, c.words)
            look.ink(this, R.id.row_words) { if (c.status == ChatStatus.NeedsYou) it.accentText else it.secondary }
            mark(this, R.id.row_mark, look, c.status, c.state)
            setOnClickFillInIntent(R.id.row_chat, WidgetAction.fill("chat", s.name))
        }

        @RequiresApi(31)
        private fun serverRow(app: App, look: WidgetLook, s: SvcEntry, state: SvcState) = RemoteViews(app.packageName, R.layout.widget_server_row).apply {
            val failed = s.error != null || state == SvcState.Failed
            look.tint(this, R.id.row_dot) {
                when {
                    failed -> look.failed(it)
                    state == SvcState.Running -> it.green
                    state == SvcState.Starting -> it.accent
                    else -> look.off(it)
                }
            }
            val words = when {
                s.error != null -> "Error in the file"
                state == SvcState.Starting -> "Starting…"
                else -> state.name
            }
            setContentDescription(R.id.row_dot, words)
            setTextViewText(R.id.row_label, s.label)
            look.ink(this, R.id.row_label) { it.label }
            // The dot and the button show a plain state. The line shows only what needs words.
            setViewVisibility(R.id.row_state, if (failed || state == SvcState.Starting) View.VISIBLE else View.GONE)
            setTextViewText(R.id.row_state, words)
            look.ink(this, R.id.row_state) { if (failed) look.failed(it) else it.secondary }
            val on = state == SvcState.Running || state == SvcState.Starting
            setImageViewResource(R.id.row_toggle, if (on) R.drawable.widget_stop else R.drawable.widget_play)
            look.tint(this, R.id.row_toggle) { it.secondary }
            setContentDescription(R.id.row_toggle, (if (on) "Stop " else "Start ") + s.label)
            setOnClickFillInIntent(R.id.row_toggle, WidgetAction.fill(if (on) "stop" else "start", s.id))
            val page = s.port != null && state == SvcState.Running
            setViewVisibility(R.id.row_open, if (page) View.VISIBLE else View.GONE)
            look.tint(this, R.id.row_open) { it.secondary }
            setContentDescription(R.id.row_open, "Open ${s.label} in the browser")
            if (page) setOnClickFillInIntent(R.id.row_open, WidgetAction.fill("open", s.id))
            setOnClickFillInIntent(R.id.row_server, WidgetAction.fill("servers"))
        }

        /** The project icons as the widget shows them: small, and here also after the app dropped its pictures. */
        private val icons = HashMap<String, Bitmap>()
        /** The icons that this drawing asked mttyd for. */
        private val asked = mutableSetOf<String>()
        private var projectsAsked = false

        /** The icon of the project that holds [path]. Null: it has none, or it still loads ([loadIcons]). */
        private fun icon(app: App, path: String): Bitmap? {
            val link = app.mttyd
            val src = projectIconAt(link.projects.value, path) ?: return null
            icons[src]?.let { return it }
            when (val pic = link.images[src]) {
                is Pic.Ready -> return rounded(pic.bitmap.asAndroidBitmap()).also { icons[src] = it }
                null -> { asked += src; link.icon(src) }
                else -> {}
            }
            return null
        }

        /** Draws once more when the icons that were missing are here. The list of projects comes only when somebody asks (App watches it). */
        private fun loadIcons(app: App) {
            val link = app.mttyd
            if (!projectsAsked && link.connected.value && link.projects.value.isEmpty()) { projectsAsked = true; link.send("projects") }
            if (asked.isEmpty()) return
            val wait = asked.toList()
            asked.clear()
            app.scope.launch {
                withTimeoutOrNull(ICON_WAIT_MS) { while (wait.any { link.images[it] is Pic.Loading }) delay(300) }
                update(app)
            }
        }

        private const val ICON_WAIT_MS = 10_000L
        private const val ICON_PX = 72

        /** The middle square of [pic], small, with round corners. */
        private fun rounded(pic: Bitmap): Bitmap {
            val out = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val to = ICON_PX.toFloat()
            canvas.drawRoundRect(0f, 0f, to, to, to / 4, to / 4, paint)
            paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
            val side = minOf(pic.width, pic.height)
            val x = (pic.width - side) / 2
            val y = (pic.height - side) / 2
            canvas.drawBitmap(pic, Rect(x, y, x + side, y + side), Rect(0, 0, ICON_PX, ICON_PX), paint)
            return out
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
        when (val action = intent.getStringExtra(ACTION)) {
            "start" -> if (id != null) {
                // The foreground service keeps the process alive while the service runs, as when the app starts it.
                if (!LinkService.running) startForegroundService(Intent(this, LinkService::class.java))
                app.services.start(id)
            }
            "chat", "new", "voice", "servers" -> {
                // An empty share opens the home with its message box.
                if (action == "new" || action == "voice") Shared.waiting.value = Shared("", emptyList())
                if (action == "voice") VoiceFirst.want()
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP).apply {
                    if (action == "chat" && !id.isNullOrEmpty()) putExtra(Notify.EXTRA_SESSION, id)
                    if (action == "servers") putExtra(Notify.EXTRA_SERVICES, true)
                })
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

        /** The extras of one tap: what to do, and on which chat, server or script. */
        fun fill(action: String, id: String = ""): Intent = Intent().putExtra(ACTION, action).putExtra(ID, id)
    }
}
