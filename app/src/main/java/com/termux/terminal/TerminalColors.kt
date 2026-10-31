package com.termux.terminal

/** The default palette: xterm 256 colors with a brighter blue. OSC 104 and a reset go back to it. */
class TerminalColorScheme {
    @JvmField val mDefaultColors = IntArray(TextStyle.NUM_INDEXED_COLORS).also { c ->
        // The 16 base colors: 8 dim, then 8 bright.
        val base = intArrayOf(
            0x000000, 0xcd0000, 0x00cd00, 0xcdcd00, 0x6495ed, 0xcd00cd, 0x00cdcd, 0xe5e5e5,
            0x7f7f7f, 0xff0000, 0x00ff00, 0xffff00, 0x5c5cff, 0xff00ff, 0x00ffff, 0xffffff,
        )
        base.copyInto(c)
        // The 216-color cube: 6 levels of red, green and blue.
        val level = intArrayOf(0, 95, 135, 175, 215, 255)
        for (i in 0 until 216) c[16 + i] = (level[i / 36] shl 16) or (level[i / 6 % 6] shl 8) or level[i % 6]
        // The 24-step grey ramp.
        for (i in 0 until 24) c[232 + i] = (8 + 10 * i) * 0x010101
        c[TextStyle.COLOR_INDEX_FOREGROUND] = 0xffffff
        c[TextStyle.COLOR_INDEX_BACKGROUND] = 0x000000
        c[TextStyle.COLOR_INDEX_CURSOR] = 0xffffff
        for (i in c.indices) c[i] = c[i] or OPAQUE
    }

    private companion object {
        const val OPAQUE = 0xff000000.toInt()
    }
}

/** The current colors of one terminal. OSC 4, 10, 11 and 12 change them. */
class TerminalColors {
    @JvmField val mCurrentColors = IntArray(TextStyle.NUM_INDEXED_COLORS)

    init { reset() }

    /** Sets one color back to the default. */
    fun reset(index: Int) { mCurrentColors[index] = COLOR_SCHEME.mDefaultColors[index] }

    /** Sets all colors back to the default. */
    fun reset() { COLOR_SCHEME.mDefaultColors.copyInto(mCurrentColors) }

    /** Sets the color at the index if the text is a valid color. */
    fun tryParseColor(intoIndex: Int, textParameter: String) {
        val c = parse(textParameter)
        if (c != 0) mCurrentColors[intoIndex] = c
    }

    companion object {
        @JvmField val COLOR_SCHEME = TerminalColorScheme()

        /**
         * Parses a color as XParseColor does: `#RGB` to `#RRRRGGGGBBBB` (the most significant bits),
         * or `rgb:R/G/B` with 1 to 4 hex digits each (scaled). Returns 0xFFRRGGBB, or 0 for an invalid text.
         */
        @JvmStatic fun parse(c: String): Int {
            try {
                val skipInitial: Int
                val skipBetween: Int
                when {
                    c[0] == '#' -> { skipInitial = 1; skipBetween = 0 }
                    c.startsWith("rgb:") -> { skipInitial = 4; skipBetween = 1 }
                    else -> return 0
                }
                val charsForColors = c.length - skipInitial - 2 * skipBetween
                if (charsForColors % 3 != 0) return 0
                val len = charsForColors / 3
                val mult = 255 / (Math.pow(2.0, len * 4.0) - 1)
                var p = skipInitial
                val r = (c.substring(p, p + len).toInt(16) * mult).toInt()
                p += len + skipBetween
                val g = (c.substring(p, p + len).toInt(16) * mult).toInt()
                p += len + skipBetween
                val b = (c.substring(p, p + len).toInt(16) * mult).toInt()
                return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            } catch (e: NumberFormatException) {
                return 0
            } catch (e: IndexOutOfBoundsException) {
                return 0
            }
        }
    }
}
