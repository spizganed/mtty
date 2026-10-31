package com.spizganed.meowtty.term

/**
 * The parameters of a CSI or DCS sequence. A missing parameter is -1.
 * A parameter after ':' is a sub-parameter of the one before it (ITU T.416, for example SGR 38:2::r:g:b).
 */
class Params {
    private val values = IntArray(MAX)
    private var subBits = 0L

    /** True after MAX parameters: the rest is dropped. */
    private var full = false

    /** The number of parameters, sub-parameters included. */
    var size = 0
        private set

    /** The raw value at the index: -1 if missing. */
    operator fun get(i: Int): Int = if (i < size) values[i] else -1

    /** The value at the index, or the default if it is missing or 0. Most CSI functions use this rule. */
    fun arg(i: Int, default: Int): Int {
        val v = get(i)
        return if (v <= 0) default else v
    }

    /** True if the parameter at the index came after ':'. */
    fun isSub(i: Int): Boolean = i < size && (subBits ushr i) and 1L == 1L

    internal fun clear() {
        size = 0
        subBits = 0
        full = false
    }

    /** Starts the first parameter, at the first digit or separator. */
    internal fun begin() {
        if (size == 0) { values[0] = -1; size = 1 }
    }

    internal fun digit(d: Int) {
        if (full) return
        begin()
        val i = size - 1
        val v = values[i]
        values[i] = minOf(if (v < 0) d else v * 10 + d, MAX_VALUE)
    }

    /** ';' (sub = false) or ':' (sub = true): starts the next parameter. Past MAX the rest is dropped. */
    internal fun next(sub: Boolean) {
        begin()
        if (size == MAX) { full = true; return }
        values[size] = -1
        if (sub) subBits = subBits or (1L shl size)
        size++
    }

    override fun toString() = (0 until size).joinToString("") { (if (it == 0) "" else if (isSub(it)) ":" else ";") + get(it) }

    companion object {
        const val MAX = 32
        const val MAX_VALUE = 65535
    }
}

/** Receives what the [Parser] finds. All code points are Unicode scalar values. */
interface ParserHandler {
    /** A graphic character in the ground state. */
    fun print(cp: Int)

    /** A C0 control (0x00 to 0x1F) other than ESC, CAN and SUB, or DEL. */
    fun execute(code: Int)

    /**
     * A CSI sequence. [intermediates] holds the private marker (one of `<=>?`) and the intermediate bytes
     * (0x20 to 0x2F), packed one byte each, first byte highest. See [Parser.pack].
     */
    fun csi(params: Params, intermediates: Int, final: Int)

    /** An escape sequence: ESC, the intermediates (packed as for [csi]), then the final byte. */
    fun esc(intermediates: Int, final: Int)

    /** An OSC string, without the terminator. [bel] is true if BEL ended it, false for ST. */
    fun osc(data: String, bel: Boolean)

    /** A DCS sequence with its data string. */
    fun dcs(params: Params, intermediates: Int, final: Int, data: String)
}

/**
 * The parser for the escape sequences of a VT terminal, with UTF-8 input. It follows the state machine of
 * Paul Williams (https://vt100.net/emu/dec_ansi_parser), with two xterm changes: BEL also ends an OSC string,
 * and the parser reads UTF-8 code points, not 8-bit chars. C1 controls (0x80 to 0x9F) do nothing, as in xterm
 * with UTF-8. APC, PM and SOS strings are read and ignored.
 */
class Parser(private val handler: ParserHandler) {
    private var state = GROUND
    private val params = Params()
    private var intermediates = 0

    /** True if a sequence has too many intermediates: it is read but not sent on. */
    private var overflow = false
    private val string = StringBuilder()

    // The UTF-8 decoder. See the Unicode standard, chapter 3, table 3-7.
    private var cp = 0
    private var needed = 0
    private var lower = 0x80
    private var upper = 0xBF

    /** Parses length bytes of the buffer, from the offset. */
    fun feed(buffer: ByteArray, offset: Int = 0, length: Int = buffer.size - offset) {
        for (i in offset until offset + length) byte(buffer[i].toInt() and 0xFF)
    }

    private fun byte(b: Int) {
        if (needed == 0) {
            when (b) {
                in 0x00..0x7F -> advance(b)
                in 0xC2..0xDF -> { needed = 1; cp = b and 0x1F }
                in 0xE0..0xEF -> {
                    needed = 2; cp = b and 0x0F
                    if (b == 0xE0) lower = 0xA0 // No overlong form.
                    if (b == 0xED) upper = 0x9F // No surrogate.
                }
                in 0xF0..0xF4 -> {
                    needed = 3; cp = b and 0x07
                    if (b == 0xF0) lower = 0x90 // No overlong form.
                    if (b == 0xF4) upper = 0x8F // Not above U+10FFFF.
                }
                else -> advance(REPLACEMENT)
            }
            return
        }
        if (b < lower || b > upper) {
            // A bad continuation byte: the sequence so far becomes one U+FFFD, and the byte starts again.
            resetUtf8()
            advance(REPLACEMENT)
            byte(b)
            return
        }
        lower = 0x80
        upper = 0xBF
        cp = (cp shl 6) or (b and 0x3F)
        if (--needed == 0) {
            val c = cp
            cp = 0
            advance(c)
        }
    }

    private fun resetUtf8() {
        cp = 0
        needed = 0
        lower = 0x80
        upper = 0xBF
    }

    /** Runs the state machine on one code point. */
    private fun advance(c: Int) {
        // The transitions from any state.
        when (c) {
            0x18, 0x1A -> { // CAN, SUB: stop the sequence. SUB prints as an error mark in DEC terminals: here it executes.
                endString()
                handler.execute(c)
                state = GROUND
                return
            }
            0x1B -> { // ESC: end a string, then start a new sequence.
                endString()
                clear()
                state = ESCAPE
                return
            }
        }
        if (c in 0x80..0x9F) return // C1 from UTF-8: nothing.

        when (state) {
            GROUND -> if (c < 0x20 || c == 0x7F) handler.execute(c) else handler.print(c)

            ESCAPE -> when {
                c < 0x20 -> handler.execute(c)
                c in 0x20..0x2F -> { collect(c); state = ESCAPE_INTERMEDIATE }
                c == '['.code -> { clear(); state = CSI_ENTRY }
                c == ']'.code -> { string.setLength(0); state = OSC_STRING }
                c == 'P'.code -> { clear(); state = DCS_ENTRY }
                c == 'X'.code || c == '^'.code || c == '_'.code -> state = IGNORE_STRING // SOS, PM, APC.
                c in 0x30..0x7E -> { escDispatch(c); state = GROUND }
                else -> {} // DEL and non-ASCII: ignore.
            }

            ESCAPE_INTERMEDIATE -> when {
                c < 0x20 -> handler.execute(c)
                c in 0x20..0x2F -> collect(c)
                c in 0x30..0x7E -> { escDispatch(c); state = GROUND }
                else -> {}
            }

            CSI_ENTRY -> when {
                c < 0x20 -> handler.execute(c)
                c in 0x20..0x2F -> { collect(c); state = CSI_INTERMEDIATE }
                c in '0'.code..'9'.code -> { params.digit(c - '0'.code); state = CSI_PARAM }
                c == ';'.code || c == ':'.code -> { params.next(c == ':'.code); state = CSI_PARAM }
                c in 0x3C..0x3F -> { collect(c); state = CSI_PARAM } // A private marker.
                c in 0x40..0x7E -> { csiDispatch(c); state = GROUND }
                else -> {}
            }

            CSI_PARAM -> when {
                c < 0x20 -> handler.execute(c)
                c in '0'.code..'9'.code -> params.digit(c - '0'.code)
                c == ';'.code || c == ':'.code -> params.next(c == ':'.code)
                c in 0x3C..0x3F -> state = CSI_IGNORE // A private marker after a parameter.
                c in 0x20..0x2F -> { collect(c); state = CSI_INTERMEDIATE }
                c in 0x40..0x7E -> { csiDispatch(c); state = GROUND }
                else -> {}
            }

            CSI_INTERMEDIATE -> when {
                c < 0x20 -> handler.execute(c)
                c in 0x20..0x2F -> collect(c)
                c in 0x30..0x3F -> state = CSI_IGNORE
                c in 0x40..0x7E -> { csiDispatch(c); state = GROUND }
                else -> {}
            }

            CSI_IGNORE -> when {
                c < 0x20 -> handler.execute(c)
                c in 0x40..0x7E -> state = GROUND
                else -> {}
            }

            DCS_ENTRY -> when {
                c < 0x20 -> {} // C0 in a DCS header: ignore.
                c in 0x20..0x2F -> { collect(c); state = DCS_INTERMEDIATE }
                c in '0'.code..'9'.code -> { params.digit(c - '0'.code); state = DCS_PARAM }
                c == ';'.code || c == ':'.code -> { params.next(c == ':'.code); state = DCS_PARAM }
                c in 0x3C..0x3F -> { collect(c); state = DCS_PARAM }
                c in 0x40..0x7E -> hook(c)
                else -> {}
            }

            DCS_PARAM -> when {
                c < 0x20 -> {}
                c in '0'.code..'9'.code -> params.digit(c - '0'.code)
                c == ';'.code || c == ':'.code -> params.next(c == ':'.code)
                c in 0x3C..0x3F -> state = DCS_IGNORE
                c in 0x20..0x2F -> { collect(c); state = DCS_INTERMEDIATE }
                c in 0x40..0x7E -> hook(c)
                else -> {}
            }

            DCS_INTERMEDIATE -> when {
                c < 0x20 -> {}
                c in 0x20..0x2F -> collect(c)
                c in 0x30..0x3F -> state = DCS_IGNORE
                c in 0x40..0x7E -> hook(c)
                else -> {}
            }

            DCS_PASSTHROUGH -> if (c != 0x7F) put(c)

            DCS_IGNORE, IGNORE_STRING -> {} // Only ESC (handled above), CAN and SUB leave these states.

            OSC_STRING -> when (c) {
                0x07 -> { // BEL ends an OSC string (xterm).
                    handler.osc(string.toString(), true)
                    string.setLength(0)
                    state = GROUND
                }
                in 0x00..0x1F, 0x7F -> {} // Other controls: ignore.
                else -> put(c)
            }
        }
    }

    /** Called when ESC, CAN or SUB stops a string. ST (ESC \) is the normal end. */
    private fun endString() {
        when (state) {
            OSC_STRING -> handler.osc(string.toString(), false)
            DCS_PASSTHROUGH -> if (!overflow) handler.dcs(params, intermediates, dcsFinal, string.toString())
        }
        string.setLength(0)
    }

    private var dcsFinal = 0

    private fun hook(c: Int) {
        dcsFinal = c
        string.setLength(0)
        state = DCS_PASSTHROUGH
    }

    /** Adds a code point to the string. A string longer than MAX_STRING is cut. */
    private fun put(c: Int) {
        if (string.length < MAX_STRING) string.appendCodePoint(c)
    }

    private fun clear() {
        params.clear()
        intermediates = 0
        overflow = false
    }

    private fun collect(c: Int) {
        if (intermediates ushr 16 != 0) overflow = true else intermediates = (intermediates shl 8) or c
    }

    private fun escDispatch(c: Int) {
        // ESC \ is ST, the end of a string: the string is already sent.
        if (c == '\\'.code && intermediates == 0) return
        if (!overflow) handler.esc(intermediates, c)
    }

    private fun csiDispatch(c: Int) {
        if (!overflow) handler.csi(params, intermediates, c)
    }

    companion object {
        const val REPLACEMENT = 0xFFFD

        /** The longest OSC or DCS string: room for a big OSC 52 clipboard copy. */
        const val MAX_STRING = 1 shl 20

        /** Packs intermediate chars as the handler gets them: pack('?') or pack('?', '$'). */
        fun pack(vararg chars: Char): Int = chars.fold(0) { acc, ch -> (acc shl 8) or ch.code }

        private const val GROUND = 0
        private const val ESCAPE = 1
        private const val ESCAPE_INTERMEDIATE = 2
        private const val CSI_ENTRY = 3
        private const val CSI_PARAM = 4
        private const val CSI_INTERMEDIATE = 5
        private const val CSI_IGNORE = 6
        private const val DCS_ENTRY = 7
        private const val DCS_PARAM = 8
        private const val DCS_INTERMEDIATE = 9
        private const val DCS_PASSTHROUGH = 10
        private const val DCS_IGNORE = 11
        private const val OSC_STRING = 12
        private const val IGNORE_STRING = 13 // SOS, PM and APC.
    }
}
