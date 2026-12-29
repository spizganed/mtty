package com.spizganed.mtty.ui.kit

import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import com.spizganed.mtty.daemon.ChatItem

/**
 * Where the user reads in each chat: one place for the app and the bubble, also after a restart of the app. It is the row at the top and how
 * far it is scrolled, not a pixel of the whole chat, so new messages and a reload do not move it. Only a scroll of the user changes it.
 */
internal class ChatPlaces(private val read: (String) -> String?, private val write: (String, String?) -> Unit) {
    /**
     * [end]: the chat follows its end. Else the message [id] is at the top, scrolled by [offset]. [key]: its row in the window [by] that
     * scrolled; a reply that streams has no id of its own yet, and other windows give their rows other keys.
     */
    data class Place(val end: Boolean, val id: String = "", val offset: Int = 0, val by: Any? = null, val key: String = "") {
        fun same(o: Place?) = o != null && end == o.end && (end || id == o.id && offset == o.offset)
        fun text() = if (end) "" else "$offset $id"
        fun at(rows: List<ChatItem>): Int = rows.indexOfFirst { it.id == id }.let { if (it >= 0 || key.isEmpty()) it else rows.indexOfFirst { r -> r.key == key } }
    }

    private val places = mutableStateMapOf<String, Place>()

    /** The place of the chat of [session], null when the user never scrolled in it. */
    operator fun get(session: String): Place? = places[session] ?: read(session)?.let(::parse)

    operator fun set(session: String, place: Place) {
        if (place.same(get(session))) return
        places[session] = place
        write(session, place.text().takeIf { !place.end && !place.id.startsWith("live") }) // the end is where a chat opens; "live" names another reply later
    }

    companion object {
        internal fun parse(s: String): Place? {
            val offset = s.substringBefore(' ').toIntOrNull() ?: return null
            return s.substringAfter(' ', "").takeIf { it.isNotEmpty() }?.let { Place(false, it, offset) }
        }

        @Volatile private var one: ChatPlaces? = null
        fun of(context: Context): ChatPlaces = one ?: synchronized(this) {
            one ?: context.applicationContext.getSharedPreferences("chat-places", Context.MODE_PRIVATE).let { p ->
                if (p.all.size > MOST) p.edit().clear().apply() // names of chats that ended long ago
                ChatPlaces({ p.getString(it, null) }, { k, v -> p.edit().putString(k, v).apply() }).also { one = it }
            }
        }
        private const val MOST = 300
    }
}
