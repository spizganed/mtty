package com.spizganed.meowtty.term

/**
 * One row of cells. A cell holds one code point ([cp]) and its style. 0 is an empty cell (it shows as a space).
 * A wide character uses 2 cells: the code point, then [WIDE_TAIL]. Combining marks and other code points of
 * the same grapheme go into [extra] for the cell.
 */
class Row(columns: Int) {
    var cp = IntArray(columns)
        private set
    var style = LongArray(columns)
        private set

    /** The code points after the first one, for each cell that has more. Null while no cell has more. */
    var extra: Array<String?>? = null
        private set

    /** True if the text continues on the next row (an automatic wrap, not a newline). */
    var wrapped = false

    /** Counts each change, so that a renderer can keep a drawn row while it does not change. */
    var version = 0L
        private set

    val columns: Int get() = cp.size

    fun touch() { version++ }

    fun set(x: Int, codePoint: Int, s: Long) {
        cp[x] = codePoint
        style[x] = s
        extra?.set(x, null)
        version++
    }

    /** Adds a combining code point to the cell. A cell keeps at most [MAX_EXTRA] UTF-16 chars of extras. */
    fun addExtra(x: Int, codePoint: Int) {
        val e = extra ?: arrayOfNulls<String>(cp.size).also { extra = it }
        val old = e[x] ?: ""
        if (old.length >= MAX_EXTRA) return
        e[x] = old + String(Character.toChars(codePoint))
        version++
    }

    fun extraAt(x: Int): String? = extra?.get(x)

    /** Clears the cells from x until end (exclusive) to empty cells with the style. */
    fun clear(from: Int, until: Int, s: Long) {
        cp.fill(0, from, until)
        style.fill(s, from, until)
        extra?.fill(null, from, until)
        version++
    }

    fun reset(s: Long) {
        clear(0, cp.size, s)
        wrapped = false
    }

    /** Copies a cell from the other row (or this row). */
    fun copyCell(to: Int, from: Row, x: Int) {
        cp[to] = from.cp[x]
        style[to] = from.style[x]
        val e = from.extra?.get(x)
        if (e != null || extra != null) {
            val mine = extra ?: arrayOfNulls<String>(cp.size).also { extra = it }
            mine[to] = e
        }
        version++
    }

    /** Changes the column count: cuts or adds empty cells at the end. */
    fun resize(columns: Int) {
        if (columns == cp.size) return
        cp = cp.copyOf(columns)
        style = style.copyOf(columns)
        extra = extra?.copyOf(columns)
        version++
    }

    /** The number of cells up to the last one that is not empty, with no style. */
    fun usedColumns(): Int {
        var n = cp.size
        while (n > 0 && cp[n - 1] == 0 && style[n - 1] == 0L) n--
        return n
    }

    /** The text of the cells from x until end (exclusive). Empty cells are spaces. */
    fun text(from: Int = 0, until: Int = cp.size, out: StringBuilder = StringBuilder()): StringBuilder {
        for (x in from until minOf(until, cp.size)) {
            val c = cp[x]
            when {
                c == WIDE_TAIL -> {}
                c == 0 -> out.append(' ')
                else -> {
                    out.appendCodePoint(c)
                    extra?.get(x)?.let { out.append(it) }
                }
            }
        }
        return out
    }

    override fun toString() = text().toString()

    companion object {
        /** The second cell of a wide character. */
        const val WIDE_TAIL = -1
        const val MAX_EXTRA = 32
    }
}
