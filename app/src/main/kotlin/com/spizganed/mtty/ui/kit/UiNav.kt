package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/** One place of the Glass shell: the top page (tab), the open chat, and the New Chat page (Welcome). */
internal data class UiPlace(val tab: Int, val chat: String?, val newChat: Boolean) {
    /** A top page shows: no chat and no New Chat page over it. */
    val page get() = chat == null && !newChat
}

/**
 * The places of the Glass shell and their back stack. The app starts on Welcome ([ROOT]: the home screen with New Chat).
 * Every change of [tab], [chat] or [newChat] puts the place before it on the stack; Back ([back]) goes to the place on top.
 * So Back goes where the user came from: a chat that opened Storage from the drawer is there again after Back.
 * - Changes in one event are one step: the stack gets the place before the first change ([pending]).
 * - A switch from one open chat to another is not a step: Back does not walk the chat tabs.
 * - A switch from one top page to another is not a step (Material): Back from a top page goes to Welcome, or to the chat
 *   that opened the first top page.
 * - A change to the place on top of the stack is a step back: the stack drops it, so there is no loop.
 * [lastBack]: the last change was a step back. The page slide reads it: a step back slides back, all other changes slide forward.
 * [chatPage]: what the chat page of the bottom bar shows, also while another page is in view: a chat, or null for the new chat.
 */
internal class UiNav(tab: Int, chat: String?, newChat: Boolean = chat == null && tab == ROOT.tab, kept: String? = null) {
    private var tabState by mutableStateOf(tab.coerceIn(GLASS_TABS.indices))
    private var chatState by mutableStateOf(chat)
    private var newChatValue by mutableStateOf(newChat)
    private var kept by mutableStateOf(kept)
    val chatPage get() = if (place.page) kept else chatState
    var lastBack by mutableStateOf(false)
        private set
    private val stack = ArrayList<UiPlace>()
    private var pending: UiPlace? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    val place get() = UiPlace(tabState, chatState, newChat)

    var tab: Int
        get() = tabState
        set(v) { if (v != tabState) { mark(); tabState = v } }
    var chat: String?
        get() = chatState
        set(v) { if (v != chatState) { mark(); chatState = v } }
    /** The home shows. Tab 0 with no chat is the home too: the chats have no page of their own, they are in the menu drawer. */
    var newChat: Boolean
        get() = newChatValue || (chatState == null && tabState == ROOT.tab)
        set(v) { if (v != newChatValue) { mark(); newChatValue = v } }

    /** [newChat] as a state for the callers that take one. */
    val newChatState: MutableState<Boolean> = object : MutableState<Boolean> {
        override var value: Boolean
            get() = this@UiNav.newChat
            set(v) { this@UiNav.newChat = v }
        override fun component1() = value
        override fun component2(): (Boolean) -> Unit = { value = it }
    }

    private fun mark() {
        lastBack = false
        if (pending != null) return
        pending = place
        kept = chatPage
        main.post(::commit)
    }

    private fun commit() {
        val from = pending ?: return
        pending = null
        val to = place
        when {
            from == to -> {}
            stack.lastOrNull() == to -> stack.removeAt(stack.lastIndex)
            from.chat != null && to.chat != null && from.tab == to.tab && !from.newChat && !to.newChat -> {}
            from.page && to.page -> {}
            else -> { stack.add(from); if (stack.size > MAX_STEPS) stack.removeAt(0) }
        }
    }

    /**
     * One step back, to the newest place on the stack whose chat is still open ([open]). With no such place, the shell goes
     * to Welcome ([ROOT]). False: the shell is at Welcome already.
     */
    fun back(open: Set<String>): Boolean {
        commit()
        while (stack.isNotEmpty()) {
            val p = stack.removeAt(stack.lastIndex)
            if (p.chat == null || p.chat in open) { go(p); return true }
        }
        if (place == ROOT) return false
        go(ROOT)
        return true
    }

    /** The chat [name] closed: the page leaves it as a step back, and the stack forgets it. */
    fun closed(name: String) {
        commit()
        stack.removeAll { it.chat == name }
        if (chatState == name) go(afterChat())
        if (kept == name) kept = null
        // The place before the chat can be the one on screen now: a Back to it would change nothing.
        while (stack.lastOrNull() == place) stack.removeAt(stack.lastIndex)
    }

    /** The page leaves the open chat as a step back (Back on its terminal screen). The chat stays on the stack. */
    fun leaveChat() {
        commit()
        if (chatState != null) go(afterChat())
    }

    /** The place when the open chat leaves: its top page, or Welcome when the chat was over it. */
    private fun afterChat() = if (tabState == ROOT.tab) ROOT else place.copy(chat = null)

    private fun go(p: UiPlace) {
        kept = chatPage
        tabState = p.tab; chatState = p.chat; newChatValue = p.newChat
        lastBack = true
    }

    companion object {
        /** Ours: the back stack keeps this many places. */
        private const val MAX_STEPS = 30
        /** Welcome: the home screen (New Chat). The app starts here; Back ends here. */
        val ROOT = UiPlace(0, null, true)
        /** A saved tab index from an older build can be out of range: the constructor clamps it. */
        val Saver = androidx.compose.runtime.saveable.Saver<UiNav, List<Any?>>(
            save = { listOf(it.tab, it.chat, it.newChat, it.chatPage) },
            restore = { UiNav(it[0] as Int, it[1] as String?, it.getOrNull(2) as? Boolean ?: false, it.getOrNull(3) as String?) },
        )
    }
}

/** The two pages of the bottom bar that are no top page of [GLASS_TABS]: the chat on screen (or the new chat), and the terminal. */
internal const val PAGE_CHAT = "chat"
internal const val PAGE_TERMINAL = "terminal"

/** The ids of every tool, in the order of the lists. [menuTools] gives their names and icons. */
internal val TOOL_IDS = listOf(PAGE_TERMINAL, "usage", "servers", "scheduled", "desktop", "pc", "tunnel", "settings")

/** The tools that are a page of Settings, by the name of that page (`SettingsPage`). */
internal val SETTINGS_PAGES = mapOf("scheduled" to "Schedules", "desktop" to "Desktop", "pc" to "Browser", "tunnel" to "Tunnel")

/** Ours: how many shortcuts a set of the bar and a row of the menu hold at most. The chat page of a set does not count. */
internal const val SET_MAX = 5
internal const val ROW_MAX = 6
/** What the bar and the foot of the menu had room for in 3.11.0 and older. */
private const val OLD_BAR = 4

/** What the user put in the [sets] of the bottom bar and in the two [rows] of the side menu. [second]: the second row shows. */
internal data class NavLayout(val sets: List<List<String>>, val rows: List<List<String>>, val second: Boolean) {
    val shownRows get() = if (second) rows else rows.take(1)

    companion object {
        /**
         * [sets], [rows] and [second] are the prefs, null until the first change. Then the pins of 3.11.0 count: [tiles] (`drawer_tiles`),
         * [desktop] (`tabbar_desktop`, 3.9.0). A menu that nobody changed has no tool that the [bar] on screen shows.
         */
        fun of(sets: String?, rows: String?, second: Boolean?, tiles: String?, desktop: Boolean, bar: Boolean): NavLayout {
            val pins = tiles?.split(',') ?: (listOf(PAGE_TERMINAL, "usage", "servers") + listOfNotNull("desktop".takeIf { desktop }))
            val old = TOOL_IDS.filter { it in pins && it != "settings" }
            val inBar = sets?.let { groups(it, SET_MAX) } ?: listOf(old.take(OLD_BAR) + "settings")
            val menu = rows?.let { groups(it, ROW_MAX) }
                ?: if (bar) listOf((TOOL_IDS - inBar.flatten().toSet()).take(OLD_BAR)) else (old + "settings").chunked(ROW_MAX)
            return NavLayout(inBar, List(2) { menu.getOrElse(it) { emptyList() } }, second ?: (rows == null && menu.size > 1))
        }

        private fun groups(text: String, max: Int) = text.split('|').map { g -> g.split(',').filter { it in TOOL_IDS }.distinct().take(max) }
    }
}

/** The pref text of sets or rows ([NavLayout.of] reads it). */
internal fun List<List<String>>.navText() = joinToString("|") { it.joinToString(",") }

/** These rows with the tool [id] in the first row that has room, or in none. */
internal fun List<List<String>>.pinned(id: String, on: Boolean): List<List<String>> {
    if (!on) return map { it - id }
    if (any { id in it }) return this
    val room = indexOfFirst { it.size < ROW_MAX }
    return mapIndexed { i, row -> if (i == room) row + id else row }
}

/** This list with the item at [from] moved to [to]. */
internal fun <T> List<T>.moved(from: Int, to: Int): List<T> = toMutableList().apply { add(to, removeAt(from)) }

/** The pages of one set of the bar, in its order: the chat is always the first. */
internal fun barPages(set: List<String>) = listOf(PAGE_CHAT) + set

/** Where [page] is in [pages]. One that is not there stands after the end. */
private fun indexIn(pages: List<String>, page: String) = pages.indexOf(page).let { if (it < 0) pages.size else it }

/** The neighbour of [page]: [side] 1 is the page to its right, -1 the one to its left. */
internal fun pageBeside(pages: List<String>, page: String, side: Int): String? = pages.getOrNull(indexIn(pages, page) + side)

/** The side that [to] comes from when [from] leaves: 1 the right, -1 the left. */
internal fun sideOf(pages: List<String>, from: String, to: String) = if (indexIn(pages, to) < indexIn(pages, from)) -1 else 1

/** The mark of the bar during a change: its place (in items, a fraction between two) and how much of it shows. A page that is not in [ids] has no mark. */
internal fun barMark(ids: List<String>, from: String, to: String?, at: Float): Pair<Float, Float> {
    val a = ids.indexOf(from)
    val b = if (to == null) a else ids.indexOf(to)
    val place = if (a < 0) b.toFloat() else if (b < 0) a.toFloat() else a + (b - a) * at
    return place to (if (a < 0) 0f else 1f - at) + (if (b < 0) 0f else at)
}

/** The terminal of the terminal page: the one that the app went to ([wanted]), else the [last] one while it is open, else the newest shell. */
internal fun frontTerminal(sessions: List<Session>, wanted: String?, last: String?): String? =
    (sessions.firstOrNull { it.name == wanted && !it.headless } ?: sessions.firstOrNull { it.name == last && !it.headless } ?: sessions.lastOrNull { it.window == SHELL })?.name

/**
 * The motion of the pages of the bottom bar. The app says which page is in view ([UiNav] and the screen); this only holds where the two
 * pages of a change stand: [from] leaves, [to] comes, [at] is how far (0 to 1). The finger, a tap and the mark of the bar share it.
 * At rest [to] is null, and only [from] composes.
 */
@Stable
internal class PageSlide(private val scope: CoroutineScope, first: String) {
    var from by mutableStateOf(first)
        private set
    var to by mutableStateOf<String?>(null)
        private set
    var at by mutableFloatStateOf(0f)
        private set
    /** 1: [to] comes from the right. */
    private var side by mutableIntStateOf(1)
    /** The page that fills most of the screen. */
    val near by derivedStateOf { if (at > 0.5f) to ?: from else from }

    /** The pages of the set in view. */
    var pages = listOf(first)
    var spec: AnimationSpec<Float> = spring()
    /** False: a drag stays with the page (a page inside it, a dialog, marked text). */
    var can: () -> Boolean = { false }
    /** A finger takes the pages: the keyboard goes. */
    var onHold: () -> Unit = {}
    /** The finger left on this page. */
    var open: (String) -> Unit = {}

    /** Where the pages go or rest. Null while a finger holds them. */
    private var goal: String? = first
    private var move: Job? = null

    fun inView(page: String) = page == from || page == to

    /** Where [page] stands, in screen widths from its place. */
    fun place(page: String): Float = when (page) { from -> -side * at; to -> side * (1f - at); else -> 1f }

    fun hold() { move?.cancel(); goal = null; onHold() }

    /** The finger moved by [step] screen widths, to the right. */
    fun drag(step: Float) {
        val x = side * at - step
        if (x == 0f) { at = 0f; return }
        val way = if (x > 0f) 1 else -1
        if (to == null || way != side) { side = way; to = pageBeside(pages, from, way) }
        at = if (to == null) 0f else abs(x).coerceAtMost(1f)
    }

    /** The page that a finger with [speed] (screen widths a second, to the right) leaves the pages on. */
    fun rest(speed: Float): String {
        val on = -side * speed
        return to?.takeIf { if (abs(on) > PAGE_FLING) on > 0f else at > 0.5f } ?: from
    }

    fun letGo(speed: Float) { val page = rest(speed); go(page, speed); open(page) }

    /** [page] is in view at once: something else moves already. */
    fun jump(page: String) { move?.cancel(); goal = page; from = page; to = null; at = 0f }

    /** Slides on to [page], from where the pages are now. A page that is far away in the bar comes from its side too, with none between. */
    fun go(page: String, speed: Float = 0f) {
        if (page == goal) return
        goal = page
        if (!inView(page)) { from = near; side = sideOf(pages, from, page); to = page; at = 0f }
        move?.cancel()
        if (to == null) return
        val comes = page == to
        move = scope.launch {
            animate(at, if (comes) 1f else 0f, -side * speed, spec) { v, _ -> at = v.coerceIn(0f, 1f) }
            if (comes) from = page
            to = null; at = 0f
        }
    }

    private companion object {
        /** Ours: a fling faster than this, in screen widths a second, changes the page. */
        const val PAGE_FLING = 1f
    }
}
