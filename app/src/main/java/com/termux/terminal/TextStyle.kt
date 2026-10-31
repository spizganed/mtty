package com.termux.terminal

/**
 * Packs the effects, the foreground color and the background color of a cell into one Long.
 * [TerminalRow.mStyle] keeps one Long for each cell. The bit layout:
 * - bits 0 to 15: 16 flags (11 in use).
 * - bits 16 to 39: the background color (only 9 bits for a color index).
 * - bits 40 to 63: the foreground color (only 9 bits for a color index).
 */
object TextStyle {
    const val CHARACTER_ATTRIBUTE_BOLD = 1
    const val CHARACTER_ATTRIBUTE_ITALIC = 1 shl 1
    const val CHARACTER_ATTRIBUTE_UNDERLINE = 1 shl 2
    const val CHARACTER_ATTRIBUTE_BLINK = 1 shl 3
    const val CHARACTER_ATTRIBUTE_INVERSE = 1 shl 4
    const val CHARACTER_ATTRIBUTE_INVISIBLE = 1 shl 5
    const val CHARACTER_ATTRIBUTE_STRIKETHROUGH = 1 shl 6

    /** DECSCA sets this bit. The selective erase functions (DECSED, DECSEL) do not erase a protected cell. */
    const val CHARACTER_ATTRIBUTE_PROTECTED = 1 shl 7

    /** Dim colors, also known as faint or half intensity. */
    const val CHARACTER_ATTRIBUTE_DIM = 1 shl 8

    /** The foreground is a 24-bit color. */
    private const val CHARACTER_ATTRIBUTE_TRUECOLOR_FOREGROUND = 1 shl 9

    /** The background is a 24-bit color. */
    private const val CHARACTER_ATTRIBUTE_TRUECOLOR_BACKGROUND = 1 shl 10

    const val COLOR_INDEX_FOREGROUND = 256
    const val COLOR_INDEX_BACKGROUND = 257
    const val COLOR_INDEX_CURSOR = 258

    /** The 256 standard colors and the 3 special ones (foreground, background, cursor). */
    const val NUM_INDEXED_COLORS = 259

    /** An opaque alpha byte marks a 24-bit color. A color index has 0 there. */
    private const val OPAQUE = 0xff000000.toInt()

    /** The normal foreground and background colors, and no effects. */
    @JvmField val NORMAL = encode(COLOR_INDEX_FOREGROUND, COLOR_INDEX_BACKGROUND, 0)

    @JvmStatic fun encode(foreColor: Int, backColor: Int, effect: Int): Long {
        var result = (effect and 0x1FF).toLong()
        result = if (foreColor and OPAQUE == OPAQUE) {
            result or CHARACTER_ATTRIBUTE_TRUECOLOR_FOREGROUND.toLong() or ((foreColor.toLong() and 0xFFFFFF) shl 40)
        } else {
            result or ((foreColor.toLong() and 0x1FF) shl 40)
        }
        result = if (backColor and OPAQUE == OPAQUE) {
            result or CHARACTER_ATTRIBUTE_TRUECOLOR_BACKGROUND.toLong() or ((backColor.toLong() and 0xFFFFFF) shl 16)
        } else {
            result or ((backColor.toLong() and 0x1FF) shl 16)
        }
        return result
    }

    @JvmStatic fun decodeForeColor(style: Long): Int =
        if (style and CHARACTER_ATTRIBUTE_TRUECOLOR_FOREGROUND.toLong() == 0L) ((style ushr 40) and 0x1FF).toInt()
        else OPAQUE or ((style ushr 40) and 0xFFFFFF).toInt()

    @JvmStatic fun decodeBackColor(style: Long): Int =
        if (style and CHARACTER_ATTRIBUTE_TRUECOLOR_BACKGROUND.toLong() == 0L) ((style ushr 16) and 0x1FF).toInt()
        else OPAQUE or ((style ushr 16) and 0xFFFFFF).toInt()

    @JvmStatic fun decodeEffect(style: Long): Int = (style and 0x7FF).toInt()
}
