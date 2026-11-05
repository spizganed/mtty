package com.spizganed.meowtty.term

/** The number of columns a code point uses: 0, 1 or 2. Controls get 0; the parser sends no controls to print. */
object Width {
    /** The widths of the Basic Multilingual Plane, one byte each: one array lookup for nearly all text. */
    private val bmp = ByteArray(0x10000) { 1 }.also { t ->
        fill(t, WidthTable.WIDE, 2)
        fill(t, WidthTable.ZERO, 0)
        for (c in 0 until 0x20) t[c] = 0
        for (c in 0x7F until 0xA0) t[c] = 0
    }

    private fun fill(t: ByteArray, ranges: IntArray, w: Byte) {
        var i = 0
        while (i < ranges.size && ranges[i] < 0x10000) {
            for (c in ranges[i]..minOf(ranges[i + 1], 0xFFFF)) t[c] = w
            i += 2
        }
    }

    @JvmStatic
    fun of(cp: Int): Int = when {
        cp < 0x10000 -> bmp[cp].toInt()
        inRanges(WidthTable.ZERO, cp) -> 0
        inRanges(WidthTable.WIDE, cp) -> 2
        else -> 1
    }

    /** A binary search in pairs of first and last code point. */
    private fun inRanges(r: IntArray, cp: Int): Boolean {
        var lo = 0
        var hi = r.size / 2 - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            when {
                r[2 * mid + 1] < cp -> lo = mid + 1
                r[2 * mid] > cp -> hi = mid - 1
                else -> return true
            }
        }
        return false
    }
}
