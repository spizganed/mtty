package com.spizganed.mtty.term

/** One search hit: the cells [start]..[end] (both included) of [line]. A line is [TermCore.scrolledRows] plus the row. */
data class FindHit(val line: Long, val start: Int, val end: Int)

/** The rows that a search reads at a time: a part of one frame. */
internal const val FIND_ROWS = 128

/**
 * The hits of [query] in the history and on the screen, oldest first, case-insensitive. A hit does not cross the end of a
 * row. A wide character is one character of the text and covers its 2 cells.
 * It goes in parts of [FIND_ROWS], so a long history holds up no frame: the rows are read here, on the thread of the terminal, and
 * [part] compares them, on another thread if it wants. When it gives false, the search ends with null.
 */
internal inline fun TermCore.find(query: String, part: (compare: () -> Unit) -> Boolean): List<FindHit>? {
    val out = ArrayList<FindHit>()
    if (query.isEmpty()) return out
    val q = query.lowercase()
    val end = scrolledRows + rows
    var line = scrolledRows - historySize // below 0 when a resize made more rows than ever scrolled
    while (true) {
        // Output between two parts can push old rows out of the history, and a resize can take rows away. A line keeps its text.
        line = maxOf(line, scrolledRows - historySize)
        val count = minOf(minOf(end, scrolledRows + rows) - line, FIND_ROWS.toLong()).toInt()
        if (count <= 0) return out
        val from = line
        val width = columns
        val cps = codePoints((from - scrolledRows).toInt(), count)
        if (!part { for (y in 0 until count) findInRow(cps, y * width, width, q, from + y, out) }) return null
        line += count
    }
}

/** Adds the hits of [q] (lowercase) in the row of [columns] cells that starts at [at] in [cps]. */
internal fun findInRow(cps: IntArray, at: Int, columns: Int, q: String, line: Long, out: MutableList<FindHit>) {
    val sb = StringBuilder(columns)
    val cells = IntArray(columns * 2)
    for (x in 0 until columns) {
        val cp = cps[at + x]
        if (cp == Row.WIDE_TAIL) continue
        val from = sb.length
        sb.appendCodePoint(if (cp <= 0) ' '.code else cp)
        for (k in from until sb.length) cells[k] = x
    }
    val text = sb.toString().lowercase()
    if (text.length != sb.length) return // a lowercase form of another length (rare): the cells would not match
    var hit = text.indexOf(q)
    while (hit >= 0) {
        val last = cells[hit + q.length - 1]
        val wide = last + 1 < columns && cps[at + last + 1] == Row.WIDE_TAIL
        out += FindHit(line, cells[hit], if (wide) last + 1 else last)
        hit = text.indexOf(q, hit + q.length)
    }
}
