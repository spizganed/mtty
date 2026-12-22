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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The sessions with a finished reply that the user did not see yet. A "done" alert of mttyd (the end of a turn, every agent)
 * marks a session, except when a window shows it now. A session that comes on screen (its chat or its terminal, in the app or
 * in a bubble, while that window is in front) is read. Kept in memory only: mttyd sends the alerts that a closed link missed.
 * Call on the main thread.
 */
class Unread {
    val sessions = MutableStateFlow<Set<String>>(emptySet())
    /** How many windows show each session now. */
    private val shown = mutableMapOf<String, Int>()

    fun done(session: String) { if (!isShown(session)) sessions.value += session }

    /** True while a window in front shows [session]: it needs no alert and no mark. */
    fun isShown(session: String) = (shown[session] ?: 0) > 0

    /** Mark as Read (the menu of an open chat): the mark goes, the next reply marks it again. */
    fun read(session: String) { sessions.value -= session }

    fun show(session: String) { shown[session] = (shown[session] ?: 0) + 1; sessions.value -= session }

    fun hide(session: String) {
        val n = (shown[session] ?: 1) - 1
        if (n > 0) shown[session] = n else shown.remove(session)
    }
}

/** The [Unread] of the app. */
@Composable
internal fun unreadSessions(): Set<String> {
    val all by (LocalContext.current.applicationContext as App).unread.sessions.collectAsState()
    return all
}

/** [session] is on screen while this shows and its window is in front: it is read, and its next reply does not mark it. */
@Composable
internal fun SeenEffect(session: String?) {
    if (session == null) return
    val unread = (LocalContext.current.applicationContext as App).unread
    LifecycleResumeEffect(session) {
        unread.show(session)
        onPauseOrDispose { unread.hide(session) }
    }
}

/** The open sessions of [sessions], other than [current], that need you or have a reply not seen yet: the count on the menu button. */
@Composable
internal fun unreadCount(sessions: List<Session>, current: String?): Int {
    val unread = unreadSessions()
    return sessions.count { it.name != current && chatStatus(it, it.name in unread).let { s -> s == ChatStatus.NeedsYou || s == ChatStatus.Done || s == ChatStatus.Failed } }
}
