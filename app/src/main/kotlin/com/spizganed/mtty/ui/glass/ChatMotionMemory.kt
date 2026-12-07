package com.spizganed.mtty.ui.glass

/**
 * What the chat rows have animated already, for the life of the process. A LazyColumn row loses its `remember` state when it
 * scrolls off the screen, and the whole list loses it when the user goes to another screen or chat. Without this memory a
 * row that comes back popped in again ([popIn]) and a reply typed itself again from 0 ([smoothReveal]).
 *
 * The keys are "<session>:<row key>" ([rowKey]). Both maps drop their oldest entries over [MAX]. The main thread only.
 */
internal object ChatMotionMemory {
    private const val MAX = 4000

    /** The rows that popped in, or that were there when their chat first showed (they never pop). */
    private val done = object : LinkedHashMap<String, Unit>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>) = size > MAX
    }

    /** The characters of a reply that the reveal showed already. */
    private val shown = object : LinkedHashMap<String, Int>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>) = size > MAX
    }

    fun rowKey(session: String, key: String) = "$session:$key"

    /** Marks the rows of [keys] as seen: they never pop in. */
    fun seen(session: String, keys: Iterable<String>) { for (k in keys) done[rowKey(session, k)] = Unit }

    /** True only the first time for a row: it may pop in now. Each later call (the row comes back) is false. */
    fun firstPop(session: String, key: String): Boolean = done.put(rowKey(session, key), Unit) == null

    /** The characters the reveal of [key] showed before; null for a reply that never showed. */
    fun revealed(key: String): Int? = shown[key]

    fun reveal(key: String, count: Int) { shown[key] = count }
}

/** The session of the chat rows below, for [ChatMotionMemory]. Empty outside a chat list (a subagent view). */
internal val LocalChatSession = androidx.compose.runtime.staticCompositionLocalOf { "" }
