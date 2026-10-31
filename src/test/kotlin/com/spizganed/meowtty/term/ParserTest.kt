package com.spizganed.meowtty.term

import org.junit.Assert.assertEquals
import org.junit.Test

class ParserTest {
    /** Writes each event as one short text, so a test compares a list of strings. */
    private class Recorder : ParserHandler {
        val events = ArrayList<String>()
        private val text = StringBuilder()

        private fun flush() {
            if (text.isNotEmpty()) { events += "print:$text"; text.setLength(0) }
        }

        fun done(): List<String> { flush(); return events }

        override fun print(cp: Int) { text.appendCodePoint(cp) }
        override fun execute(code: Int) { flush(); events += "exec:$code" }
        override fun csi(params: Params, intermediates: Int, final: Int) {
            flush(); events += "csi:${chars(intermediates)}$params${final.toChar()}"
        }
        override fun esc(intermediates: Int, final: Int) { flush(); events += "esc:${chars(intermediates)}${final.toChar()}" }
        override fun osc(data: String, bel: Boolean) { flush(); events += "osc:$data:${if (bel) "bel" else "st"}" }
        override fun dcs(params: Params, intermediates: Int, final: Int, data: String) {
            flush(); events += "dcs:${chars(intermediates)}$params${final.toChar()}:$data"
        }

        private fun chars(packed: Int): String {
            var p = packed
            val s = StringBuilder()
            while (p != 0) { s.insert(0, (p and 0xFF).toChar()); p = p ushr 8 }
            return s.toString()
        }
    }

    private fun parse(vararg input: Any): List<String> {
        val r = Recorder()
        val p = Parser(r)
        for (part in input) when (part) {
            is String -> p.feed(part.toByteArray(Charsets.UTF_8))
            is ByteArray -> p.feed(part)
            else -> error("bad input")
        }
        return r.done()
    }

    @Test fun printsText() = assertEquals(listOf("print:hello"), parse("hello"))

    @Test fun executesControls() = assertEquals(listOf("print:a", "exec:13", "exec:10", "print:b"), parse("a\r\nb"))

    @Test fun csiWithParams() = assertEquals(listOf("csi:1;2H"), parse("\u001b[1;2H"))

    @Test fun csiMissingParams() {
        assertEquals(listOf("csi:H"), parse("\u001b[H"))
        assertEquals(listOf("csi:-1;5H"), parse("\u001b[;5H"))
        assertEquals(listOf("csi:3;-1H"), parse("\u001b[3;H"))
    }

    @Test fun csiPrivateMarker() = assertEquals(listOf("csi:?1049h"), parse("\u001b[?1049h"))

    @Test fun csiIntermediate() {
        assertEquals(listOf("csi: 2q"), parse("\u001b[2 q"))
        assertEquals(listOf("csi:?\$25p"), parse("\u001b[?25\$p"))
    }

    @Test fun csiSubParams() {
        val r = Recorder()
        var got: Params? = null
        Parser(object : ParserHandler by r {
            override fun csi(params: Params, intermediates: Int, final: Int) {
                assertEquals(6, params.size)
                assertEquals(38, params[0])
                assertEquals(2, params[1])
                assertEquals(-1, params[2])
                assertEquals(255, params[5])
                assertEquals(false, params.isSub(0))
                assertEquals(true, params.isSub(1))
                assertEquals(true, params.isSub(5))
                got = params
            }
        }).feed("\u001b[38:2::10:20:255m".toByteArray())
        assertEquals("38:2:-1:10:20:255", got.toString())
    }

    @Test fun argDefaults() {
        var p: Params? = null
        Parser(object : ParserHandler by Recorder() {
            override fun csi(params: Params, intermediates: Int, final: Int) { p = params }
        }).feed("\u001b[0;;7A".toByteArray())
        assertEquals(1, p!!.arg(0, 1))
        assertEquals(1, p!!.arg(1, 1))
        assertEquals(7, p!!.arg(2, 1))
        assertEquals(1, p!!.arg(3, 1))
    }

    @Test fun bigParamIsCapped() = assertEquals(listOf("csi:65535A"), parse("\u001b[99999999A"))

    @Test fun tooManyParamsAreDropped() {
        val many = (1..40).joinToString(";")
        val events = parse("\u001b[${many}m")
        assertEquals("csi:" + (1..32).joinToString(";") + "m", events.single())
    }

    @Test fun controlInsideCsiExecutes() = assertEquals(listOf("exec:8", "csi:5C"), parse("\u001b[5\bC"))

    @Test fun canAbortsSequence() = assertEquals(listOf("exec:24", "print:5C"), parse("\u001b[\u00185C"))

    @Test fun markerAfterParamIgnoresSequence() = assertEquals(listOf("print:x"), parse("\u001b[1?2hx"))

    @Test fun escSequences() {
        assertEquals(listOf("esc:7", "esc:8"), parse("\u001b7\u001b8"))
        assertEquals(listOf("esc:(0", "print:q", "esc:(B"), parse("\u001b(0q\u001b(B"))
        assertEquals(listOf("esc:#8"), parse("\u001b#8"))
    }

    @Test fun oscWithBel() = assertEquals(listOf("osc:0;my title:bel"), parse("\u001b]0;my title\u0007"))

    @Test fun oscWithSt() = assertEquals(listOf("osc:2;tïtle 🐱:st", "print:x"), parse("\u001b]2;tïtle 🐱\u001b\\x"))

    @Test fun oscEndsAtNewEscape() = assertEquals(listOf("osc:8;;http://a:st", "csi:m"), parse("\u001b]8;;http://a\u001b[m"))

    @Test fun dcsString() = assertEquals(listOf("dcs:+q:544e"), parse("\u001bP+q544e\u001b\\"))

    @Test fun dcsWithParams() = assertEquals(listOf("dcs:\$1r:0;1m"), parse("\u001bP1\$r0;1m\u001b\\"))

    @Test fun apcIsIgnored() = assertEquals(listOf("print:ab"), parse("a\u001b_Gf=100;AAAA\u001b\\b"))

    @Test fun splitSequence() = assertEquals(listOf("print:a", "csi:12;3H", "print:b"), parse("a\u001b[1", "2;", "3Hb"))

    @Test fun utf8() = assertEquals(listOf("print:é日🐱"), parse("é日🐱"))

    @Test fun utf8SplitAcrossFeeds() {
        val bytes = "日".toByteArray()
        assertEquals(listOf("print:日"), parse(bytes.copyOfRange(0, 1), bytes.copyOfRange(1, 3)))
    }

    @Test fun utf8Invalid() {
        // A lone continuation byte, a cut sequence before ASCII, an overlong form and a surrogate.
        assertEquals(listOf("print:�a"), parse(byteArrayOf(0x80.toByte(), 'a'.code.toByte())))
        assertEquals(listOf("print:�a"), parse(byteArrayOf(0xE6.toByte(), 0x97.toByte(), 'a'.code.toByte())))
        assertEquals(listOf("print:��"), parse(byteArrayOf(0xC0.toByte(), 0xAF.toByte())))
        assertEquals(listOf("print:���"), parse(byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte())))
    }

    @Test fun utf8CutByEscape() = assertEquals(listOf("print:�", "csi:m"), parse(byteArrayOf(0xE6.toByte()), "\u001b[m"))

    @Test fun c1IsIgnored() = assertEquals(listOf("print:ab"), parse("a\u009bb"))
}
