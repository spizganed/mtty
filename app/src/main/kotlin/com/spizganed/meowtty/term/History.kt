package com.spizganed.meowtty.term

/** The scroll history: a ring of rows. Row 0 is the oldest. When it is full, a new row drops the oldest one. */
class History(val capacity: Int) {
    private var buf = arrayOfNulls<Row>(maxOf(capacity, 1))
    private var start = 0

    var size = 0
        private set

    operator fun get(i: Int): Row = buf[(start + i) % buf.size]!!

    /** Adds a row at the end. Returns the dropped oldest row, so that the caller can use it again, or null. */
    fun push(row: Row): Row? {
        if (capacity == 0) return row
        if (size < capacity) {
            buf[(start + size) % buf.size] = row
            size++
            return null
        }
        val old = buf[start]
        buf[start] = row
        start = (start + 1) % buf.size
        return old
    }

    fun clear() {
        buf.fill(null)
        start = 0
        size = 0
    }

    /** Puts these rows in, oldest first. Keeps only the newest [capacity] rows. */
    fun replace(rows: List<Row>) {
        clear()
        for (r in rows.subList(maxOf(0, rows.size - capacity), rows.size)) push(r)
    }
}
