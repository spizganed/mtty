package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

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
 */
internal class UiNav(tab: Int, chat: String?, newChat: Boolean = chat == null && tab == ROOT.tab) {
    private var tabState by mutableStateOf(tab.coerceIn(GLASS_TABS.indices))
    private var chatState by mutableStateOf(chat)
    private var newChatValue by mutableStateOf(newChat)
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
            save = { listOf(it.tab, it.chat, it.newChat) },
            restore = { UiNav(it[0] as Int, it[1] as String?, it.getOrNull(2) as? Boolean ?: false) },
        )
    }
}
