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
    val qAscii = isAscii(q)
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
        if (!part {
                var sb: StringBuilder? = null
                var cells: IntArray? = null
                for (y in 0 until count) {
                    val at = y * width
                    if (qAscii && findInRowAscii(cps, at, width, q, from + y, out)) continue
                    val b = sb ?: StringBuilder(width).also { sb = it }
                    val c = cells ?: IntArray(width * 2).also { cells = it }
                    findInRowUnicode(cps, at, width, q, from + y, out, b, c)
                }
            }) return null
        line += count
    }
}

private fun isAscii(s: String): Boolean {
    for (i in 0 until s.length) if (s[i].code >= 128) return false
    return true
}

/** Fast zero-allocation ASCII search for a row. Returns false if the row contains non-ASCII or wide chars. */
internal fun findInRowAscii(cps: IntArray, at: Int, columns: Int, q: String, line: Long, out: MutableList<FindHit>): Boolean {
    for (x in 0 until columns) {
        val cp = cps[at + x]
        if (cp >= 128 || cp == Row.WIDE_TAIL) return false
    }
    val qLen = q.length
    val limit = columns - qLen
    if (limit < 0) return true
    val first = q[0].code
    var x = 0
    while (x <= limit) {
        var c = cps[at + x]
        c = if (c <= 0) ' '.code else if (c in 'A'.code..'Z'.code) c + 32 else c
        if (c == first) {
            var k = 1
            while (k < qLen) {
                var ck = cps[at + x + k]
                ck = if (ck <= 0) ' '.code else if (ck in 'A'.code..'Z'.code) ck + 32 else ck
                if (ck != q[k].code) break
                k++
            }
            if (k == qLen) {
                out += FindHit(line, x, x + qLen - 1)
                x += qLen
                continue
            }
        }
        x++
    }
    return true
}

/** Adds the hits of [q] (lowercase) in the row of [columns] cells that starts at [at] in [cps]. */
internal fun findInRow(cps: IntArray, at: Int, columns: Int, q: String, line: Long, out: MutableList<FindHit>) {
    if (isAscii(q) && findInRowAscii(cps, at, columns, q, line, out)) return
    findInRowUnicode(cps, at, columns, q, line, out, StringBuilder(columns), IntArray(columns * 2))
}

internal fun findInRowUnicode(
    cps: IntArray,
    at: Int,
    columns: Int,
    q: String,
    line: Long,
    out: MutableList<FindHit>,
    sb: StringBuilder,
    cells: IntArray,
) {
    sb.setLength(0)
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
